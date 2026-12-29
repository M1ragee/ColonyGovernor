package com.mirage.colonygovernor.core;

import com.minecolonies.api.IMinecoloniesAPI;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.workerbuildings.ITownHall;
import com.minecolonies.api.entity.citizen.Skill;
import com.minecolonies.api.entity.citizen.citizenhandlers.ICitizenSkillHandler;
import com.minecolonies.api.colony.buildings.HiringMode;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.AbstractBuildingModule;
import com.minecolonies.api.colony.buildings.modules.IAssignsJob;
import com.minecolonies.api.colony.buildings.modules.IBuildingModule;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.minecolonies.api.colony.managers.interfaces.ICitizenManager;
import com.minecolonies.api.colony.permissions.Action;
import com.minecolonies.api.colony.requestsystem.manager.IRequestManager;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.resolver.IRequestResolver;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.colony.workorders.IServerWorkOrder;
import com.minecolonies.api.colony.workorders.IWorkManager;
import com.minecolonies.api.colony.workorders.IWorkOrder;
import com.minecolonies.api.colony.workorders.WorkOrderType;
import com.minecolonies.core.colony.buildings.modules.settings.BoolSetting;
import com.minecolonies.core.colony.buildings.modules.WorkerBuildingModule;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingBuilder;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingTownHall;
import com.minecolonies.core.colony.workorders.WorkOrderBuilding;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.GovernorManager;
import com.mirage.colonygovernor.ModGovernorJobs;
import com.mirage.colonygovernor.plan.ColonyPlan;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Point d'entree unique vers l'API MineColonies pour la lecture de l'etat, les permissions, les messages,
 * les chantiers (IWorkOrder), les Builders (equilibrage multi-Builders), les requetes bloquees, les entrepots et l'embauche native.
 */
public final class ColonyFacade {

    /** Une requete bloquee (en attente du joueur ou en reessai faute de stock). */
    public record BlockedRequest(Component buildingName, Component itemDescription) {
    }

    /** Bilan des requetes bloquees de la colonie. */
    public record BlockerSummary(int totalBlocked, List<BlockedRequest> samples) {
    }

    /** Bilan des entrepots de la colonie. */
    public record WarehouseSummary(int warehouseCount, int totalItems, int usedSlots, int totalSlots) {
    }

    /** Un Batisseur construit, employe, non manuel et actuellement libre. */
    public record FreeBuilder(BlockPos pos, BuildingBuilder building, int level, Component displayName) {
    }

    private ColonyFacade() {
    }

    /** Cle stable "dimension#id" : les ids de colonie sont propres a chaque dimension. */
    public static String keyOf(IColony colony) {
        return colony.getDimension().location() + "#" + colony.getID();
    }

    public static long gameTime(IColony colony) {
        return colony.getWorld() != null ? colony.getWorld().getGameTime() : 0L;
    }

    /** Retrouve une colonie cote serveur par sa dimension et son identifiant. */
    public static IColony colonyById(ResourceLocation dimensionId, int colonyId) {
        var manager = IMinecoloniesAPI.getInstance().getColonyManager();
        if (manager == null || dimensionId == null) {
            return null;
        }
        ResourceKey<Level> dimKey = ResourceKey.create(Registries.DIMENSION, dimensionId);
        return manager.getColonyByDimension(colonyId, dimKey);
    }

    /** Copie defensive de toutes les colonies connues du gestionnaire MineColonies. */
    public static List<IColony> allColonies() {
        var manager = IMinecoloniesAPI.getInstance().getColonyManager();
        if (manager == null) {
            return List.of();
        }
        return new ArrayList<>(manager.getAllColonies());
    }

    public static Set<String> activeColonyKeys() {
        Set<String> keys = new HashSet<>();
        for (IColony colony : allColonies()) {
            if (colony != null) {
                keys.add(keyOf(colony));
            }
        }
        return keys;
    }

    public static IColony colonyAt(ServerPlayer player) {
        return IMinecoloniesAPI.getInstance().getColonyManager().getIColony(player.level(), player.blockPosition());
    }

    public static boolean canManage(IColony colony, Player player) {
        return colony.getPermissions().hasPermission(player, Action.MANAGE_HUTS);
    }

    public static ColonyState snapshot(IColony colony) {
        ICitizenManager citizens = colony.getCitizenManager();
        int vacant = GovernorManager.findVacancies(colony).stream().mapToInt(GovernorManager.Vacancy::free).sum();
        return new ColonyState(
                colony.getID(),
                colony.getName(),
                citizens.getCurrentCitizenCount(),
                citizens.getMaxCitizens(),
                GovernorManager.findUnemployed(colony).size(),
                vacant,
                colony.getOverallHappiness(),
                colony.isColonyUnderAttack(),
                gameTime(colony)
        );
    }

    public static void notifyOfficers(IColony colony, Component message) {
        List<Player> recipients = colony.getMessagePlayerEntities();
        if (recipients.isEmpty()) {
            ColonyGovernorMod.LOGGER.info(
                    "[Colony Governor] Proposal created for colony {} but no officer is online to be notified; use /governor proposals.",
                    colony.getName());
            return;
        }
        for (Player player : recipients) {
            if (player instanceof ServerPlayer serverPlayer) {
                serverPlayer.sendSystemMessage(message);
            }
        }
    }

    public static Component buildingDisplayName(IBuilding building) {
        if (building == null) {
            return Component.literal("?");
        }
        String custom = building.getCustomName();
        if (custom != null && !custom.isBlank()) {
            return Component.literal(custom);
        }
        String rawName = building.getBuildingDisplayName();
        if (rawName != null && !rawName.isBlank()) {
            return Component.translatable(rawName);
        }
        String schematic = building.getSchematicName();
        return Component.literal(schematic != null ? schematic : "?");
    }

    public static boolean isBuiltAndActive(IBuilding building) {
        return building != null && building.getBuildingLevel() > 0;
    }

    public static boolean isBuilderBuilding(IBuilding building) {
        if (building == null) {
            return false;
        }
        if (building instanceof BuildingBuilder) {
            return true;
        }
        String cls = building.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (cls.contains("builder") && !cls.contains("structure")) {
            return true;
        }
        String display = building.getBuildingDisplayName();
        return display != null && display.toLowerCase(Locale.ROOT).contains("builder");
    }

    public static boolean isCourierBuilding(IBuilding building) {
        if (building == null || building instanceof IWareHouse
                || building instanceof BuildingBuilder || building instanceof BuildingTownHall) {
            return false;
        }
        String cls = building.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (cls.contains("deliveryman") || cls.contains("courier")) {
            return true;
        }
        String display = building.getBuildingDisplayName();
        if (display != null && !display.isBlank()) {
            String d = display.toLowerCase(Locale.ROOT);
            return d.contains("deliveryman") || d.contains("courier");
        }
        return false;
    }

    public static boolean isGuardBuilding(IBuilding building) {
        if (building == null) {
            return false;
        }
        String cls = building.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (cls.contains("guard") || cls.contains("barracks")
                || cls.contains("archery") || cls.contains("combatacademy")) {
            return true;
        }
        String display = building.getBuildingDisplayName();
        if (display != null && !display.isBlank()) {
            String d = display.toLowerCase(Locale.ROOT);
            return d.contains("guard") || d.contains("barracks");
        }
        return false;
    }

    public static boolean isWarehouseBuilding(IBuilding building) {
        return building instanceof IWareHouse;
    }


    // ------------------------------------------------------------------ chantiers (IWorkOrder) & Builders

    public static List<IServerWorkOrder> workOrders(IColony colony) {
        IWorkManager wm = colony.getWorkManager();
        if (wm == null) {
            return List.of();
        }
        return new ArrayList<>(wm.getWorkOrders().values());
    }

    public static boolean hasWorkOrderFor(IColony colony, BlockPos buildingPos) {
        if (buildingPos == null) {
            return false;
        }
        for (IWorkOrder wo : workOrders(colony)) {
            if (wo != null && buildingPos.equals(wo.getLocation())) {
                return true;
            }
        }
        return false;
    }

    /** Niveau le plus eleve parmi les Cabanes de Batisseur construites dans la colonie (0 si aucune). */
    public static int highestBuilderLevel(IColony colony) {
        int maxLevel = 0;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!isBuiltAndActive(b) || !isBuilderBuilding(b)) {
                continue;
            }
            maxLevel = Math.max(maxLevel, b.getBuildingLevel());
        }
        return maxLevel;
    }

    /**
     * Liste les Builders construits, employes, non regles sur Manual et sans WorkOrder actif.
     * Trie du plus haut niveau au plus bas.
     */
    public static List<FreeBuilder> findFreeBuilders(IColony colony) {
        Set<BlockPos> busyBuilders = new HashSet<>();
        for (IWorkOrder wo : workOrders(colony)) {
            if (wo != null && wo.isClaimed() && wo.getClaimedBy() != null) {
                busyBuilders.add(wo.getClaimedBy());
            }
        }

        List<FreeBuilder> free = new ArrayList<>();
        for (Map.Entry<BlockPos, IBuilding> entry : colony.getServerBuildingManager().getBuildings().entrySet()) {
            BlockPos pos = entry.getKey();
            if (busyBuilders.contains(pos)) {
                continue;
            }
            if (!(entry.getValue() instanceof BuildingBuilder builder)) {
                continue;
            }
            if (!isBuiltAndActive(builder)) {
                continue;
            }
            if (builder.getManualMode() || builder.getAllAssignedCitizen().isEmpty() || builder.hasWorkOrder()) {
                continue;
            }
            free.add(new FreeBuilder(pos, builder, builder.getBuildingLevel(), buildingDisplayName(builder)));
        }

        free.sort(Comparator.comparingInt(FreeBuilder::level).reversed());
        return free;
    }

    /**
     * Liste les WorkOrders reclames en file d'attente sur un Builder qui a deja un autre chantier actif,
     * afin de les reequilibrer vers un deuxieme Builder libre.
     */
    public static List<IServerWorkOrder> findQueuedWorkOrdersOnBusyBuilders(IColony colony) {
        Map<BlockPos, List<IServerWorkOrder>> byBuilder = new HashMap<>();
        for (IServerWorkOrder wo : workOrders(colony)) {
            if (wo != null && wo.isClaimed() && wo.getClaimedBy() != null) {
                byBuilder.computeIfAbsent(wo.getClaimedBy(), k -> new ArrayList<>()).add(wo);
            }
        }

        List<IServerWorkOrder> queued = new ArrayList<>();
        for (Map.Entry<BlockPos, List<IServerWorkOrder>> entry : byBuilder.entrySet()) {
            List<IServerWorkOrder> list = entry.getValue();
            if (list.size() < 2) {
                continue;
            }
            IBuilding rawBuilder = colony.getServerBuildingManager().getBuildings().get(entry.getKey());
            int activeId = -1;
            if (rawBuilder instanceof BuildingBuilder bb) {
                IWorkOrder active = bb.getWorkOrder();
                if (active != null) {
                    activeId = active.getID();
                }
            }
            boolean keptOne = false;
            for (IServerWorkOrder wo : list) {
                if (activeId >= 0 && wo.getID() == activeId) {
                    keptOne = true;
                    continue;
                }
                if (activeId < 0 && !keptOne) {
                    keptOne = true;
                    continue;
                }
                queued.add(wo);
            }
        }
        return queued;
    }

    /** Verifie si un Builder donne peut prendre en charge un WorkOrder (niveau et distance). */
    public static boolean canBuilderHandle(IColony colony, BuildingBuilder builder, IWorkOrder workOrder) {
        if (builder == null || workOrder == null) {
            return false;
        }
        if (workOrder instanceof WorkOrderBuilding wob) {
            return wob.canBuild(builder);
        }
        BlockPos targetPos = workOrder.getLocation();
        IBuilding target = targetPos != null ? colony.getServerBuildingManager().getBuildings().get(targetPos) : null;
        return target != null && target.canBeBuiltByBuilder(builder.getBuildingLevel());
    }

    /** Assigne explicitement un Builder libre a un WorkOrder non reclame. */
    public static int assignBuilderToWorkOrder(IColony colony, int workOrderId, BlockPos builderPos) {
        IWorkManager wm = colony.getWorkManager();
        if (wm == null || builderPos == null) {
            return 0;
        }
        IServerWorkOrder wo = wm.getWorkOrder(workOrderId);
        if (wo == null || wo.isClaimed()) {
            return 0;
        }
        IBuilding rawBuilder = colony.getServerBuildingManager().getBuildings().get(builderPos);
        if (!(rawBuilder instanceof BuildingBuilder builder)
                || !builder.isBuilt()
                || builder.getManualMode()
                || builder.getAllAssignedCitizen().isEmpty()
                || builder.hasWorkOrder()) {
            return 0;
        }
        for (IWorkOrder existing : workOrders(colony)) {
            if (existing != null && existing.isClaimed() && builderPos.equals(existing.getClaimedBy())) {
                return 0;
            }
        }
        if (!canBuilderHandle(colony, builder, wo)) {
            return 0;
        }

        wo.setClaimedBy(builderPos);
        wm.setDirty(true);
        return 1;
    }

    /**
     * Reassigne un WorkOrder en file d'attente (non demarre) depuis un Builder surcharge vers un Builder libre,
     * sans jamais interrompre le chantier actuellement en cours du premier Builder.
     */
    public static int reassignBuilderToWorkOrder(IColony colony, int workOrderId, BlockPos newBuilderPos) {
        IWorkManager wm = colony.getWorkManager();
        if (wm == null || newBuilderPos == null) {
            return 0;
        }
        IServerWorkOrder wo = wm.getWorkOrder(workOrderId);
        if (wo == null || !wo.isClaimed() || newBuilderPos.equals(wo.getClaimedBy())) {
            return 0;
        }

        BlockPos oldBuilderPos = wo.getClaimedBy();
        if (oldBuilderPos != null) {
            IBuilding rawOld = colony.getServerBuildingManager().getBuildings().get(oldBuilderPos);
            if (rawOld instanceof BuildingBuilder oldBuilder) {
                IWorkOrder active = oldBuilder.getWorkOrder();
                if (active != null && active.getID() == workOrderId) {
                    return 0; // Ne jamais interrompre un chantier deja demarre
                }
            }
        }

        IBuilding rawNew = colony.getServerBuildingManager().getBuildings().get(newBuilderPos);
        if (!(rawNew instanceof BuildingBuilder newBuilder)
                || !newBuilder.isBuilt()
                || newBuilder.getManualMode()
                || newBuilder.getAllAssignedCitizen().isEmpty()
                || newBuilder.hasWorkOrder()) {
            return 0;
        }
        for (IWorkOrder existing : workOrders(colony)) {
            if (existing != null && existing.isClaimed() && newBuilderPos.equals(existing.getClaimedBy())) {
                return 0;
            }
        }
        if (!canBuilderHandle(colony, newBuilder, wo)) {
            return 0;
        }

        wo.setClaimedBy(newBuilderPos);
        wm.setDirty(true);
        return 1;
    }

    /**
     * Demande la construction ou l'amelioration d'un batiment.
     * Selectionne un Builder LIBRE (le plus proche compatible) ou laisse le WorkOrder non reclame (BlockPos.ZERO)
     * pour qu'un deuxieme Builder puisse le prendre des qu'il est disponible (jamais empile sur un Builder occupe).
     */
    public static int requestBuildingUpgrade(IColony colony, BlockPos buildingPos) {
        if (buildingPos == null || hasWorkOrderFor(colony, buildingPos)) {
            return 0;
        }
        IBuilding building = colony.getServerBuildingManager().getBuildings().get(buildingPos);
        if (building == null) {
            return 0;
        }

        BlockPos builderPos = findBuilderForUpgrade(colony, building, buildingPos);
        Player officer = colony.getMessagePlayerEntities().stream().findFirst().orElse(null);
        if (officer != null) {
            building.requestUpgrade(officer, builderPos);
            if (hasWorkOrderFor(colony, buildingPos)) {
                return 1;
            }
        }

        // Repli autonome (ou aucun officier connecte) : creation directe du WorkOrderBuilding
        IWorkManager wm = colony.getWorkManager();
        if (wm == null) {
            return 0;
        }
        WorkOrderType type = building.getBuildingLevel() <= 0 ? WorkOrderType.BUILD : WorkOrderType.UPGRADE;
        WorkOrderBuilding workOrder = WorkOrderBuilding.create(type, building);
        if (workOrder == null || !workOrder.isValid(colony)) {
            ColonyGovernorMod.LOGGER.warn(
                    "[Colony Governor] Could not create autonomous WorkOrder for {} in colony {}.",
                    building.getSchematicName(), colony.getName());
            return 0;
        }
        if (!BlockPos.ZERO.equals(builderPos)) {
            IBuilding b = colony.getServerBuildingManager().getBuildings().get(builderPos);
            if (b instanceof BuildingBuilder bb && !bb.getManualMode() && !bb.hasWorkOrder() && workOrder.canBuild(bb)) {
                boolean busy = workOrders(colony).stream()
                        .anyMatch(existing -> existing != null && existing.isClaimed() && builderPos.equals(existing.getClaimedBy()));
                if (!busy) {
                    workOrder.setClaimedBy(builderPos);
                }
            }
        }
        wm.addWorkOrder(workOrder, false);
        wm.setDirty(true);
        return hasWorkOrderFor(colony, buildingPos) ? 1 : 0;
    }

    /**
     * Choisit un Builder LIBRE compatible (le plus proche du chantier).
     * Si tous les Builders sont occupes, retourne BlockPos.ZERO afin que le WorkOrder reste libre
     * dans la file commune au lieu d'etre empile sur le premier Builder.
     */
    private static BlockPos findBuilderForUpgrade(IColony colony, IBuilding target, BlockPos targetPos) {
        if ((target instanceof BuildingBuilder
                || ColonyPlan.matchesBuilding("builder", target.getSchematicName(), target.getBuildingDisplayName()))
                && target.getBuildingLevel() == 0) {
            return targetPos;
        }
        int requiredLevel = Math.max(1, target.getBuildingLevel() + 1);
        BlockPos bestFree = null;
        double bestDistSq = Double.MAX_VALUE;

        for (FreeBuilder fb : findFreeBuilders(colony)) {
            if (fb.level() < requiredLevel) {
                continue;
            }
            double distSq = fb.pos().distSqr(targetPos);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                bestFree = fb.pos();
            }
        }
        return bestFree != null ? bestFree : BlockPos.ZERO;
    }

    public static int setWorkOrderPriority(IColony colony, int workOrderId, int priority) {
        IWorkManager wm = colony.getWorkManager();
        if (wm == null) {
            return 0;
        }
        IServerWorkOrder wo = wm.getWorkOrder(workOrderId);
        if (wo == null || wo.getPriority() == priority) {
            return 0;
        }
        wo.setPriority(priority);
        wm.setDirty(true);
        return 1;
    }

    // ------------------------------------------------------------------ requetes bloquees & entrepots

    /**
     * Recense les requetes ouvertes gerees par le PlayerResolver ou le RetryingRequestResolver
     * (en attente d'intervention joueur ou bloquees faute de stock), Builders en priorite.
     */
    public static BlockerSummary inspectBlockers(IColony colony, int maxSamples) {
        IRequestManager rm = colony.getRequestManager();
        if (rm == null) {
            return new BlockerSummary(0, List.of());
        }

        Object playerResolver = rm.getPlayerResolver();
        Object retryingResolver = rm.getRetryingRequestResolver();
        if (playerResolver == null && retryingResolver == null) {
            return new BlockerSummary(0, List.of());
        }

        List<IBuilding> orderedBuildings = new ArrayList<>(colony.getServerBuildingManager().getBuildings().values());
        orderedBuildings.sort(Comparator.comparing((IBuilding b) -> !(b instanceof BuildingBuilder)));

        Set<IToken<?>> seen = new HashSet<>();
        List<BlockedRequest> samples = new ArrayList<>();
        int total = 0;

        for (IBuilding building : orderedBuildings) {
            if (building == null) {
                continue;
            }
            var byType = building.getOpenRequestsByRequestableType();
            if (byType == null || byType.isEmpty()) {
                continue;
            }

            Component buildingName = null;
            for (Collection<IToken<?>> tokens : byType.values()) {
                if (tokens == null) {
                    continue;
                }
                for (IToken<?> token : tokens) {
                    if (token == null || !seen.add(token)) {
                        continue;
                    }
                    try {
                        IRequestResolver<?> resolver = rm.getResolverForRequest(token);
                        if (resolver == null
                                || (!resolver.equals(playerResolver) && !resolver.equals(retryingResolver))) {
                            continue;
                        }
                        IRequest<?> request = rm.getRequestForToken(token);
                        if (request == null) {
                            continue;
                        }
                        total++;
                        if (samples.size() < maxSamples) {
                            if (buildingName == null) {
                                buildingName = buildingDisplayName(building);
                            }
                            Component desc = request.getShortDisplayString();
                            samples.add(new BlockedRequest(
                                    buildingName,
                                    desc != null ? desc : Component.literal("?")
                            ));
                        }
                    } catch (IllegalArgumentException ignored) {
                        // Jeton deja ferme ou retire entre-temps
                    }
                }
            }
        }

        return new BlockerSummary(total, List.copyOf(samples));
    }

    /** Lecture legere de l'occupation et du volume d'objets des entrepots (IWareHouse). */
    public static WarehouseSummary inspectWarehouses(IColony colony) {
        List<IWareHouse> warehouses = colony.getServerBuildingManager().getWareHouses();
        if (warehouses == null || warehouses.isEmpty()) {
            return new WarehouseSummary(0, 0, 0, 0);
        }

        int builtCount = 0;
        int totalItems = 0;
        int usedSlots = 0;
        int totalSlots = 0;

        for (IWareHouse wh : warehouses) {
            if (!isBuiltAndActive(wh)) {
                continue;
            }
            builtCount++;
            List<IItemHandler> handlers = wh.getHandlers();
            if (handlers == null) {
                continue;
            }
            for (IItemHandler handler : handlers) {
                if (handler == null) {
                    continue;
                }
                int slots = handler.getSlots();
                totalSlots += slots;
                for (int i = 0; i < slots; i++) {
                    ItemStack stack = handler.getStackInSlot(i);
                    if (!stack.isEmpty()) {
                        usedSlots++;
                        totalItems += stack.getCount();
                    }
                }
            }
        }

        return new WarehouseSummary(builtCount, totalItems, usedSlots, totalSlots);
    }

    // ------------------------------------------------------------------ logements & impulsion

    public record HousingSummary(int usedBeds, int totalBeds, int opportunities, double avgDistance) {
    }

    public record RehomeSuggestion(
            int citizenId,
            String citizenName,
            String workBuildingName,
            BlockPos targetHomePos,
            String targetHomeName,
            double oldDistance,
            double newDistance
    ) {
    }

    public static HousingSummary housingStats(IColony colony) {
        int used = 0;
        int total = 0;
        double distSum = 0.0;
        int distCount = 0;

        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null || !b.isBuilt()) {
                continue;
            }
            for (IBuildingModule mod : b.getModules()) {
                if (mod instanceof com.minecolonies.core.colony.buildings.modules.LivingBuildingModule living) {
                    total += living.getModuleMax();
                    used += living.getAssignedCitizen().size();
                }
            }
        }

        for (var citizen : colony.getCitizenManager().getCitizens()) {
            IBuilding home = citizen.getHomeBuilding();
            IBuilding work = citizen.getWorkBuilding();
            if (home != null && work != null) {
                distSum += Math.sqrt(home.getPosition().distSqr(work.getPosition()));
                distCount++;
            }
        }
        double avg = distCount > 0 ? distSum / distCount : 0.0;
        return new HousingSummary(used, total, rehomeSuggestions(colony, 12.0, 50).size(), avg);
    }

    public static List<RehomeSuggestion> rehomeSuggestions(IColony colony, double minGainBlocks, int maxResults) {
        List<IBuilding> housesWithRoom = new ArrayList<>();
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null || !b.isBuilt()) {
                continue;
            }
            for (IBuildingModule mod : b.getModules()) {
                if (mod instanceof com.minecolonies.core.colony.buildings.modules.LivingBuildingModule living
                        && living.getAssignedCitizen().size() < living.getModuleMax()) {
                    housesWithRoom.add(b);
                    break;
                }
            }
        }
        if (housesWithRoom.isEmpty()) {
            return List.of();
        }

        List<RehomeSuggestion> out = new ArrayList<>();
        for (var citizen : colony.getCitizenManager().getCitizens()) {
            IBuilding work = citizen.getWorkBuilding();
            IBuilding home = citizen.getHomeBuilding();
            if (work == null || home == null) {
                continue;
            }
            double currentDist = Math.sqrt(home.getPosition().distSqr(work.getPosition()));
            IBuilding bestHouse = null;
            double bestDist = currentDist;

            for (IBuilding house : housesWithRoom) {
                if (house.getPosition().equals(home.getPosition())) {
                    continue;
                }
                double d = Math.sqrt(house.getPosition().distSqr(work.getPosition()));
                if (currentDist - d >= minGainBlocks && d < bestDist) {
                    bestDist = d;
                    bestHouse = house;
                }
            }

            if (bestHouse != null) {
                out.add(new RehomeSuggestion(
                        citizen.getId(),
                        citizen.getName(),
                        buildingDisplayName(work).getString(),
                        bestHouse.getPosition(),
                        buildingDisplayName(bestHouse).getString(),
                        currentDist,
                        bestDist
                ));
                if (out.size() >= maxResults) {
                    break;
                }
            }
        }
        return out;
    }

    public static int applyRehome(IColony colony, int citizenId, BlockPos targetHomePos) {
        com.minecolonies.api.colony.ICitizenData citizen = null;
        for (var c : colony.getCitizenManager().getCitizens()) {
            if (c != null && c.getId() == citizenId) {
                citizen = c;
                break;
            }
        }
        IBuilding newHome = colony.getServerBuildingManager().getBuildings().get(targetHomePos);
        if (citizen == null || newHome == null) {
            return 0;
        }
        IBuilding oldHome = citizen.getHomeBuilding();
        if (oldHome != null && oldHome.getPosition().equals(targetHomePos)) {
            return 0;
        }
        if (oldHome != null) {
            oldHome.onCleanUp(citizen);
        }
        citizen.setHomeBuilding(newHome);
        newHome.markDirty();
        if (oldHome != null) {
            oldHome.markDirty();
        }
        return 1;
    }

    public static int boostWorkerForBuilding(IColony colony, BlockPos buildingPos, int durationSeconds) {
        return boostWorkerEffects(colony, buildingPos, durationSeconds, 0, false);
    }

    /** Applique Vitesse (et Hate optionnelle sur les Batisseurs) aux ouvriers d'un batiment. */
    public static int boostWorkerEffects(IColony colony, BlockPos buildingPos, int durationSeconds, int amplifier, boolean includeHaste) {
        IBuilding building = colony.getServerBuildingManager().getBuildings().get(buildingPos);
        if (building == null || building.getAllAssignedCitizen().isEmpty()) {
            return 0;
        }
        int ticks = Math.max(40, durationSeconds * 20);
        int amp = Math.max(0, Math.min(2, amplifier));
        int applied = 0;
        for (var citizenData : building.getAllAssignedCitizen()) {
            var opt = citizenData.getEntity();
            if (opt.isPresent()) {
                var entity = opt.get();
                entity.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                        net.minecraft.world.effect.MobEffects.MOVEMENT_SPEED, ticks, amp, false, false));
                if (includeHaste) {
                    entity.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                            net.minecraft.world.effect.MobEffects.DIG_SPEED, ticks, amp, false, false));
                }
                applied++;
            }
        }
        return applied;
    }

    public static void rewardGovernorXp(IColony colony, double xpAmount) {
        GovernorManager.getAssignedGovernor(colony).ifPresent(gov -> {
            gov.getEntity().ifPresent(entity -> {
                var expHandler = entity.getCitizenExperienceHandler();
                if (expHandler != null) {
                    expHandler.addExperience(xpAmount);
                }
            });
        });
    }


    // ------------------------------------------------------------------ nomination Gouverneur & demographie (v1.1)

    public record GovernorCandidate(
            int citizenId,
            String name,
            int intelligence,
            int knowledge,
            String currentJobName,
            boolean isCurrentGovernor
    ) {
        public int score() {
            return intelligence + knowledge;
        }
    }

    /** Liste les citoyens adultes eligibles au poste de Gouverneur, tries par potentiel (INT + KNO). */
    public static List<GovernorCandidate> listGovernorCandidates(IColony colony) {
        List<GovernorCandidate> out = new ArrayList<>();
        if (colony == null || colony.getCitizenManager() == null) {
            return out;
        }
        int currentGovId = GovernorManager.getAssignedGovernor(colony).map(ICitizenData::getId).orElse(-1);

        for (ICitizenData c : colony.getCitizenManager().getCitizens()) {
            if (c == null || c.isChild()) {
                continue;
            }
            int intel = 1;
            int kno = 1;
            ICitizenSkillHandler sh = c.getCitizenSkillHandler();
            if (sh != null) {
                intel = Math.max(1, sh.getLevel(Skill.Intelligence));
                kno = Math.max(1, sh.getLevel(Skill.Knowledge));
            }
            String jobLabel = "-";
            IBuilding work = c.getWorkBuilding();
            if (work != null) {
                jobLabel = buildingDisplayName(work).getString();
            }
            out.add(new GovernorCandidate(
                    c.getId(),
                    c.getName() != null ? c.getName() : ("#" + c.getId()),
                    intel,
                    kno,
                    jobLabel,
                    c.getId() == currentGovId
            ));
        }
        out.sort(Comparator.comparingInt(GovernorCandidate::score).reversed().thenComparing(GovernorCandidate::name));
        return out;
    }

    /** Nomme un citoyen precis au poste de Gouverneur et retourne un message clair pour l'interface. */
    public static Component appointGovernor(IColony colony, int citizenId) {
        if (colony == null || colony.getCitizenManager() == null) {
            return Component.translatable("com.colonygovernor.gui.feedback.governor_appoint_failed");
        }
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null) {
            return Component.translatable("com.colonygovernor.gui.feedback.no_townhall");
        }
        WorkerBuildingModule govModule = th.getModule(ModGovernorJobs.GOVERNOR_WORK_MODULE);
        if (govModule == null) {
            return Component.translatable("com.colonygovernor.gui.feedback.governor_appoint_failed");
        }
        govModule.setHiringMode(HiringMode.MANUAL);
        if (govModule.getModuleMax() <= 0) {
            int req = GovernorConfig.SERVER_SPEC.isLoaded() ? GovernorConfig.SERVER.minTownHallLevel.get() : 1;
            return Component.translatable("com.colonygovernor.gui.feedback.townhall_too_low", req);
        }

        ICitizenData target = null;
        for (ICitizenData c : colony.getCitizenManager().getCitizens()) {
            if (c != null && c.getId() == citizenId && !c.isChild()) {
                target = c;
                break;
            }
        }
        if (target == null) {
            return Component.translatable("com.colonygovernor.gui.feedback.governor_appoint_failed");
        }

        String name = target.getName() != null ? target.getName() : ("#" + citizenId);
        if (govModule.getAssignedCitizen().contains(target)) {
            return Component.translatable("com.colonygovernor.gui.feedback.governor_appointed_named", name);
        }

        for (ICitizenData oldGov : new ArrayList<>(govModule.getAssignedCitizen())) {
            govModule.removeCitizen(oldGov);
        }

        IBuilding oldWork = target.getWorkBuilding();
        if (oldWork != null && !oldWork.equals(th)) {
            for (IBuildingModule mod : oldWork.getModules()) {
                if (mod instanceof IAssignsJob oldJob && oldJob.getAssignedCitizen().contains(target)) {
                    oldJob.removeCitizen(target);
                }
            }
            oldWork.markDirty();
        }

        boolean assigned = govModule.assignCitizen(target);
        if (assigned) {
            th.markDirty();
            target.markDirty(0);
            return Component.translatable("com.colonygovernor.gui.feedback.governor_appointed_named", name);
        }
        return Component.translatable("com.colonygovernor.gui.feedback.governor_appoint_failed");
    }

    /** Compatibilite directe booleenne. */
    public static boolean hireSpecificGovernor(IColony colony, int citizenId) {
        ITownHall th = colony != null ? colony.getServerBuildingManager().getTownHall() : null;
        if (th == null) return false;
        appointGovernor(colony, citizenId);
        WorkerBuildingModule govModule = th.getModule(ModGovernorJobs.GOVERNOR_WORK_MODULE);
        if (govModule == null) return false;
        for (ICitizenData c : govModule.getAssignedCitizen()) {
            if (c != null && c.getId() == citizenId) return true;
        }
        return false;
    }

    /** Compte le nombre d'enfants presents dans la colonie (declencheur de l'Ecole). */
    public static int countChildren(IColony colony) {
        if (colony == null || colony.getCitizenManager() == null) {
            return 0;
        }
        int children = 0;
        for (ICitizenData c : colony.getCitizenManager().getCitizens()) {
            if (c != null && c.isChild()) {
                children++;
            }
        }
        return children;
    }

    /** Compte le nombre de batiments batis L1+ correspondant a une cle ou un type. */
    public static int countBuiltByKey(IColony colony, String... keys) {
        int count = 0;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!isBuiltAndActive(b)) continue;
            String cls = b.getClass().getSimpleName().toLowerCase(Locale.ROOT);
            String disp = b.getBuildingDisplayName() != null ? b.getBuildingDisplayName().toLowerCase(Locale.ROOT) : "";
            String sch = b.getSchematicName() != null ? b.getSchematicName().toLowerCase(Locale.ROOT) : "";
            for (String raw : keys) {
                if (raw == null || raw.isBlank()) continue;
                String k = raw.toLowerCase(Locale.ROOT);
                if (cls.contains(k) || disp.contains(k) || sch.contains(k)) {
                    count++;
                    break;
                }
            }
        }
        return count;
    }

    // ------------------------------------------------------------------ embauche native de MineColonies

    /** Reglage "Auto Worker Hiring" de l'hotel de ville (vrai = MineColonies embauche seul). */
    public static boolean isNativeAutoHiring(IColony colony) {
        var settings = colony.getSettings();
        if (settings == null) {
            return false;
        }
        BoolSetting setting = settings.getSetting(BuildingTownHall.AUTO_HIRING_MODE);
        return setting != null && setting.getValue();
    }

    /** @return true si la valeur a change. */
    public static boolean setNativeAutoHiring(IColony colony, boolean enabled) {
        var settings = colony.getSettings();
        if (settings == null) {
            return false;
        }
        BoolSetting setting = settings.getSetting(BuildingTownHall.AUTO_HIRING_MODE);
        if (setting == null || setting.getValue() == enabled) {
            return false;
        }
        setting.trigger();
        if (settings instanceof AbstractBuildingModule module) {
            module.markDirty();
        }
        return true;
    }

    /** Nombre de postes regles sur "Automatic" par batiment : MineColonies les remplit seul quoi qu'il arrive. */
    public static int countNativeAutoModules(IColony colony) {
        int count = 0;
        for (IBuilding building : colony.getServerBuildingManager().getBuildings().values()) {
            for (IBuildingModule module : building.getModules()) {
                if (module instanceof IAssignsJob jobModule && jobModule.getHiringMode() == HiringMode.AUTO) {
                    count++;
                }
            }
        }
        return count;
    }
}
