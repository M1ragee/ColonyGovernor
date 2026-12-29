package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.interactionhandling.IInteractionResponseHandler;
import com.minecolonies.api.entity.citizen.citizenhandlers.ICitizenHappinessHandler;
import com.minecolonies.api.entity.citizen.happiness.IHappinessModifier;
import com.minecolonies.api.util.constant.HappinessConstants;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingLumberjack;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.GovernorManager;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.items.IItemHandler;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Capteur global de tous les signaux citoyens & audit d'activite reelle (v1.5.1) :
 * - Bulles/interactions natives MineColonies (IInteractionResponseHandler).
 * - Modificateurs de bonheur negatifs et saturation des racks.
 * - Audit d'activite reelle en journee (hors pluie/raid) :
 *   * Special Bucheron (BuildingLumberjack) : detecte zone restreinte vide, absence d'arbres a 32 blocs,
 *     ou replantation desactivee.
 *   * Detecte les recolteurs/ouvriers bloques (immobiles <= 2 blocs sur 4 cycles de jour + isIdleAtJob/!isWorking).
 */
public final class CitizenPulseMonitor {

    public enum MessageKind {
        SATURATED_STOCK,
        NEED_TOOL,
        SECURITY,
        HOUSING,
        HEALTH,
        FOOD,
        IDLE,
        OTHER
    }

    public record CitizenSignal(
            int citizenId,
            String citizenName,
            String buildingName,
            BlockPos buildingPos,
            MessageKind kind,
            String text
    ) {
    }

    public record RackStatus(
            BlockPos buildingPos,
            String buildingName,
            boolean isBuilder,
            int usedSlots,
            int totalSlots,
            int freeSlots,
            int fillPercent
    ) {
        public boolean isSaturated(int builderThresholdPct) {
            if (totalSlots <= 0) return false;
            int threshold = isBuilder ? builderThresholdPct : 85;
            return fillPercent >= threshold || (isBuilder && totalSlots >= 9 && freeSlots <= 2);
        }

        public boolean isCritical() {
            return totalSlots > 0 && (fillPercent >= 90 || freeSlots <= 1);
        }
    }

    private record ActivityTrack(BlockPos lastPos, int stagnantCycles) {
    }

    private static final int MAX_SIGNALS = 24;
    private static final int STAGNANT_ALERT_CYCLES = 4;

    private static final Map<String, List<CitizenSignal>> LAST_SIGNALS = new ConcurrentHashMap<>();
    private static final Map<String, List<RackStatus>> LAST_RACKS = new ConcurrentHashMap<>();
    private static final Map<String, Map<Integer, ActivityTrack>> ACTIVITY_TRACKS = new ConcurrentHashMap<>();

    private static volatile boolean INTERACTIONS_LOOKED_UP = false;
    private static volatile Method GET_INTERACTIONS_METHOD = null;

    private CitizenPulseMonitor() {
    }

    public static List<CitizenSignal> activeSignals(IColony colony) {
        return LAST_SIGNALS.getOrDefault(ColonyFacade.keyOf(colony), List.of());
    }

    public static List<RackStatus> saturatedBuildings(IColony colony) {
        return LAST_RACKS.getOrDefault(ColonyFacade.keyOf(colony), List.of());
    }

    public static void resetAll() {
        LAST_SIGNALS.clear();
        LAST_RACKS.clear();
        ACTIVITY_TRACKS.clear();
    }

    public static void scan(IColony colony) {
        String key = ColonyFacade.keyOf(colony);
        List<CitizenSignal> signals = new ArrayList<>();
        List<RackStatus> saturated = new ArrayList<>();
        Set<BlockPos> saturatedPositions = new HashSet<>();
        int threshold = GovernorConfig.SERVER_SPEC.isLoaded() ? GovernorConfig.SERVER.rackSaturationPercent.get() : 75;

        // 1. Saturation des racks par batiment (hors Entrepots)
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!ColonyFacade.isBuiltAndActive(b) || ColonyFacade.isWarehouseBuilding(b)) {
                continue;
            }
            List<IItemHandler> handlers = b.getHandlers();
            if (handlers == null || handlers.isEmpty()) {
                continue;
            }
            int used = 0;
            int total = 0;
            for (IItemHandler h : handlers) {
                if (h == null) continue;
                int slots = h.getSlots();
                total += slots;
                for (int i = 0; i < slots; i++) {
                    ItemStack st = h.getStackInSlot(i);
                    if (!st.isEmpty()) {
                        used++;
                    }
                }
            }
            if (total <= 0) continue;
            int free = total - used;
            int pct = (used * 100) / total;
            boolean isBuilder = ColonyFacade.isBuilderBuilding(b);
            RackStatus rs = new RackStatus(
                    b.getPosition(),
                    ColonyFacade.buildingDisplayName(b).getString(),
                    isBuilder,
                    used, total, free, pct
            );
            if (rs.isSaturated(threshold)) {
                saturated.add(rs);
                saturatedPositions.add(rs.buildingPos());
                if (signals.size() < MAX_SIGNALS) {
                    signals.add(new CitizenSignal(
                            -1,
                            rs.buildingName(),
                            rs.buildingName(),
                            rs.buildingPos(),
                            MessageKind.SATURATED_STOCK,
                            rs.buildingName() + " racks " + pct + "% (" + used + "/" + total + ")"
                    ));
                }
            }
        }

        // 2. Audit dedie des cabanes de Bucheron (zone restreinte vide / absence d'arbres / replantation OFF)
        ServerLevel serverLevel = colony.getWorld() instanceof ServerLevel sl ? sl : null;
        Set<BlockPos> flaggedLumberjacks = new HashSet<>();
        if (serverLevel != null && !RaidCrisisManager.isUnderRaid(colony)) {
            for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
                if (!(b instanceof BuildingLumberjack lj) || !ColonyFacade.isBuiltAndActive(lj)) {
                    continue;
                }
                if (lj.getAllAssignedCitizen().isEmpty()) {
                    continue;
                }
                BlockPos pos = lj.getPosition();
                if (!serverLevel.isLoaded(pos)) {
                    continue;
                }
                Component bComp = ColonyFacade.buildingDisplayName(lj);
                String bName = bComp.getString();
                if (lj.shouldRestrict() && lj.getStartRestriction() != null && lj.getEndRestriction() != null
                        && !BlockPos.ZERO.equals(lj.getStartRestriction()) && !BlockPos.ZERO.equals(lj.getEndRestriction())) {
                    int logs = ColonyDistricts.countLogsInBox(serverLevel, lj.getStartRestriction(), lj.getEndRestriction(), 2);
                    if (logs == 0) {
                        flaggedLumberjacks.add(pos);
                        if (signals.size() < MAX_SIGNALS) {
                            signals.add(new CitizenSignal(-1, bName, bName, pos, MessageKind.IDLE,
                                    Component.translatable("com.colonygovernor.signal.forester_restrict_empty").getString()));
                        }
                        NotificationInbox.push(colony, "forester:restrict_empty:" + pos.asLong(), Component.translatable(
                                "com.colonygovernor.alert.forester_restrict_empty", colony.getName(), bComp));
                    }
                } else {
                    int logs = ColonyDistricts.countLogsInRadius(serverLevel, pos, 32, 3);
                    if (logs < 4) {
                        flaggedLumberjacks.add(pos);
                        if (signals.size() < MAX_SIGNALS) {
                            signals.add(new CitizenSignal(-1, bName, bName, pos, MessageKind.IDLE,
                                    Component.translatable("com.colonygovernor.signal.forester_no_trees").getString()));
                        }
                        NotificationInbox.push(colony, "forester:no_trees:" + pos.asLong(), Component.translatable(
                                "com.colonygovernor.alert.forester_no_trees", colony.getName(), bComp, pos.getX(), pos.getY(), pos.getZ()));
                    } else if (!lj.shouldReplant() && logs < 12) {
                        if (signals.size() < MAX_SIGNALS) {
                            signals.add(new CitizenSignal(-1, bName, bName, pos, MessageKind.IDLE,
                                    Component.translatable("com.colonygovernor.signal.forester_no_replant").getString()));
                        }
                    }
                }
            }
        }

        // 3. Messages & interactions citoyens + modificateurs de bonheur + audit d'activite reelle
        boolean isWorkDaylight = serverLevel != null
                && !serverLevel.isRaining()
                && !RaidCrisisManager.isUnderRaid(colony)
                && isWorkHours(serverLevel.getDayTime());
        int governorId = GovernorManager.getAssignedGovernor(colony).map(ICitizenData::getId).orElse(-1);
        Map<Integer, ActivityTrack> tracks = ACTIVITY_TRACKS.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
        Set<Integer> seenIds = new HashSet<>();

        for (ICitizenData c : colony.getCitizenManager().getCitizens()) {
            if (c == null) continue;
            int cid = c.getId();
            seenIds.add(cid);

            IBuilding work = c.getWorkBuilding();
            String cName = c.getName() != null ? c.getName() : "?";
            String bName = work != null ? ColonyFacade.buildingDisplayName(work).getString() : "-";
            BlockPos bPos = work != null ? work.getPosition() : BlockPos.ZERO;

            boolean hasInteractionSignal = false;
            for (IInteractionResponseHandler handler : readInteractionsSafely(c)) {
                if (handler == null || !handler.isValid(c)) {
                    continue;
                }
                Component inq = handler.getInquiry();
                String text = inq != null ? inq.getString() : "";
                if (text.isBlank()) continue;
                hasInteractionSignal = true;
                MessageKind kind = classify(text);
                if (signals.size() < MAX_SIGNALS) {
                    signals.add(new CitizenSignal(cid, cName, bName, bPos, kind, text));
                }
            }

            ICitizenHappinessHandler hh = c.getCitizenHappinessHandler();
            if (hh != null && signals.size() < MAX_SIGNALS) {
                for (String modId : HappinessConstants.VALID_HAPPINESS_MODIFIERS) {
                    IHappinessModifier mod = hh.getModifier(modId);
                    if (mod != null && mod.getFactor(c) < 0.85) {
                        MessageKind kind = kindForHappiness(modId);
                        if (kind != MessageKind.OTHER) {
                            signals.add(new CitizenSignal(cid, cName, bName, bPos, kind, cName + ": " + modId));
                            if (signals.size() >= MAX_SIGNALS) break;
                        }
                    }
                }
            }

            // Audit d'activite reelle sur recolteurs/producteurs continus (hors garde/gouverneur/malade)
            if (isWorkDaylight && cid != governorId && work != null && c.getJob() != null
                    && ColonyFacade.isBuiltAndActive(work) && isContinuousWorkerBuilding(work)
                    && c.getDiseaseModifier() >= 0.99
                    && !hasInteractionSignal
                    && !saturatedPositions.contains(bPos)
                    && !flaggedLumberjacks.contains(bPos)) {
                var entOpt = c.getEntity();
                if (entOpt.isPresent()) {
                    BlockPos curPos = entOpt.get().blockPosition();
                    ActivityTrack prev = tracks.get(cid);
                    int stagnant = 0;
                    if (prev != null && prev.lastPos() != null && prev.lastPos().distSqr(curPos) <= 4.0) {
                        stagnant = prev.stagnantCycles() + 1;
                    }
                    tracks.put(cid, new ActivityTrack(curPos, stagnant));

                    if (stagnant >= STAGNANT_ALERT_CYCLES && (c.isIdleAtJob() || !c.isWorking())) {
                        if (signals.size() < MAX_SIGNALS) {
                            signals.add(new CitizenSignal(
                                    cid, cName, bName, curPos, MessageKind.IDLE,
                                    Component.translatable("com.colonygovernor.signal.worker_stalled", bName).getString()
                            ));
                        }
                        NotificationInbox.push(colony, "stalled:" + cid + ":" + (ColonyFacade.gameTime(colony) / 6000L),
                                Component.translatable("com.colonygovernor.alert.worker_stalled",
                                        colony.getName(), cName, bName, curPos.getX(), curPos.getY(), curPos.getZ()));
                    }
                }
            } else {
                tracks.remove(cid);
            }
        }

        tracks.keySet().retainAll(seenIds);
        LAST_SIGNALS.put(key, List.copyOf(signals));
        LAST_RACKS.put(key, List.copyOf(saturated));
    }

    private static boolean isWorkHours(long rawDayTime) {
        long t = ((rawDayTime % 24000L) + 24000L) % 24000L;
        return t >= 1000L && t <= 11500L;
    }

    private static boolean isContinuousWorkerBuilding(IBuilding b) {
        if (ColonyFacade.isGuardBuilding(b) || ColonyFacade.isBuilderBuilding(b)
                || ColonyFacade.isCourierBuilding(b) || ColonyFacade.isWarehouseBuilding(b)) {
            return false;
        }
        String s = b.getSchematicName() != null ? b.getSchematicName().toLowerCase(Locale.ROOT) : "";
        String cls = b.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        return s.contains("lumberjack") || s.contains("forester") || s.contains("miner") || s.contains("quarry")
                || s.contains("farm") || s.contains("fisher") || s.contains("plantation")
                || cls.contains("lumberjack") || cls.contains("miner") || cls.contains("farmer") || cls.contains("fisher");
    }

    private static Collection<IInteractionResponseHandler> readInteractionsSafely(ICitizenData citizen) {
        if (!INTERACTIONS_LOOKED_UP) {
            INTERACTIONS_LOOKED_UP = true;
            for (String candidate : new String[]{"getInteractions", "getInteractionHandlers", "getChatHandlers"}) {
                try {
                    Method m = citizen.getClass().getMethod(candidate);
                    if (Collection.class.isAssignableFrom(m.getReturnType())) {
                        GET_INTERACTIONS_METHOD = m;
                        break;
                    }
                } catch (NoSuchMethodException ignored) {
                }
            }
            if (GET_INTERACTIONS_METHOD == null) {
                for (Method m : ICitizenData.class.getMethods()) {
                    if (m.getParameterCount() == 0 && m.getName().toLowerCase(Locale.ROOT).contains("interact")
                            && (Collection.class.isAssignableFrom(m.getReturnType())
                            || Map.class.isAssignableFrom(m.getReturnType()))) {
                        GET_INTERACTIONS_METHOD = m;
                        break;
                    }
                }
            }
        }
        Method m = GET_INTERACTIONS_METHOD;
        if (m == null) {
            return List.of();
        }
        try {
            Object raw = m.invoke(citizen);
            if (raw instanceof Collection<?> col) {
                List<IInteractionResponseHandler> out = new ArrayList<>();
                for (Object o : col) {
                    if (o instanceof IInteractionResponseHandler h) out.add(h);
                }
                return out;
            }
            if (raw instanceof Map<?, ?> map) {
                List<IInteractionResponseHandler> out = new ArrayList<>();
                for (Object o : map.values()) {
                    if (o instanceof IInteractionResponseHandler h) out.add(h);
                }
                return out;
            }
        } catch (ReflectiveOperationException ignored) {
        }
        return List.of();
    }

    private static MessageKind classify(String raw) {
        String s = raw.toLowerCase(Locale.ROOT);
        if (s.contains("full") || s.contains("plein") || s.contains("satur") || s.contains("rack")
                || s.contains("inventory") || s.contains("inventaire") || s.contains("no space") || s.contains("espace")) {
            return MessageKind.SATURATED_STOCK;
        }
        if (s.contains("axe") || s.contains("hache") || s.contains("shovel") || s.contains("pelle")
                || s.contains("pickaxe") || s.contains("pioche") || s.contains("hoe") || s.contains("houe")
                || s.contains("sword") || s.contains("tool") || s.contains("outil")) {
            return MessageKind.NEED_TOOL;
        }
        if (s.contains("guard") || s.contains("garde") || s.contains("raid") || s.contains("unsafe") || s.contains("protect")) {
            return MessageKind.SECURITY;
        }
        if (s.contains("bed") || s.contains("house") || s.contains("home") || s.contains("lit") || s.contains("maison") || s.contains("logement")) {
            return MessageKind.HOUSING;
        }
        if (s.contains("sick") || s.contains("malade") || s.contains("heal") || s.contains("hospital") || s.contains("soin")) {
            return MessageKind.HEALTH;
        }
        if (s.contains("food") || s.contains("hungry") || s.contains("faim") || s.contains("nourriture") || s.contains("eat")) {
            return MessageKind.FOOD;
        }
        if (s.contains("idle") || s.contains("nothing") || s.contains("inactif")) {
            return MessageKind.IDLE;
        }
        return MessageKind.OTHER;
    }

    private static MessageKind kindForHappiness(String modId) {
        if (HappinessConstants.SECURITY.equals(modId)) return MessageKind.SECURITY;
        if (HappinessConstants.HOMELESSNESS.equals(modId)) return MessageKind.HOUSING;
        if (HappinessConstants.HEALTH.equals(modId)) return MessageKind.HEALTH;
        if (HappinessConstants.FOOD.equals(modId)) return MessageKind.FOOD;
        if (HappinessConstants.IDLEATJOB.equals(modId)) return MessageKind.IDLE;
        return MessageKind.OTHER;
    }
}
