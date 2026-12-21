package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.minecolonies.api.colony.interactionhandling.IInteractionResponseHandler;
import com.minecolonies.api.entity.citizen.citizenhandlers.ICitizenHappinessHandler;
import com.minecolonies.api.entity.citizen.happiness.IHappinessModifier;
import com.minecolonies.api.util.constant.HappinessConstants;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingBuilder;
import com.mirage.colonygovernor.GovernorConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.items.IItemHandler;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Capteur global de tous les signaux et messages citoyens (v1.0) :
 * - Bulles/interactions natives MineColonies (IInteractionResponseHandler via lookup reflectif cache sur ICitizenData).
 * - Tous les modificateurs de bonheur (HappinessConstants.VALID_HAPPINESS_MODIFIERS).
 * - Saturation reelle des racks/coffres sur chaque batiment (Builders >= 75%, autres ouvriers >= 85%).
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

    private static final int MAX_SIGNALS = 24;
    private static final Map<String, List<CitizenSignal>> LAST_SIGNALS = new ConcurrentHashMap<>();
    private static final Map<String, List<RackStatus>> LAST_RACKS = new ConcurrentHashMap<>();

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
    }

    public static void scan(IColony colony) {
        List<CitizenSignal> signals = new ArrayList<>();
        List<RackStatus> saturated = new ArrayList<>();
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

        // 2. Messages & interactions citoyens + modificateurs de bonheur
        for (ICitizenData c : colony.getCitizenManager().getCitizens()) {
            if (c == null) continue;
            IBuilding work = c.getWorkBuilding();
            String cName = c.getName() != null ? c.getName() : "?";
            String bName = work != null ? ColonyFacade.buildingDisplayName(work).getString() : "-";
            BlockPos bPos = work != null ? work.getPosition() : BlockPos.ZERO;

            for (IInteractionResponseHandler handler : readInteractionsSafely(c)) {
                if (handler == null || !handler.isValid(c)) {
                    continue;
                }
                Component inq = handler.getInquiry();
                String text = inq != null ? inq.getString() : "";
                if (text.isBlank()) continue;
                MessageKind kind = classify(text);
                if (signals.size() < MAX_SIGNALS) {
                    signals.add(new CitizenSignal(c.getId(), cName, bName, bPos, kind, text));
                }
            }

            // Modificateurs de bonheur negatifs non couverts par une bulle
            ICitizenHappinessHandler hh = c.getCitizenHappinessHandler();
            if (hh != null && signals.size() < MAX_SIGNALS) {
                for (String modId : HappinessConstants.VALID_HAPPINESS_MODIFIERS) {
                    IHappinessModifier mod = hh.getModifier(modId);
                    if (mod != null && mod.getFactor(c) < 0.85) {
                        MessageKind kind = kindForHappiness(modId);
                        if (kind != MessageKind.OTHER) {
                            signals.add(new CitizenSignal(c.getId(), cName, bName, bPos, kind, cName + ": " + modId));
                            if (signals.size() >= MAX_SIGNALS) break;
                        }
                    }
                }
            }
        }

        String key = ColonyFacade.keyOf(colony);
        LAST_SIGNALS.put(key, List.copyOf(signals));
        LAST_RACKS.put(key, List.copyOf(saturated));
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
