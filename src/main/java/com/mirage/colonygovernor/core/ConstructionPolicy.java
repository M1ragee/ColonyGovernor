package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.workorders.IServerWorkOrder;
import com.minecolonies.api.colony.workorders.IWorkOrder;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.core.ColonyFacade.FreeBuilder;
import com.mirage.colonygovernor.plan.ColonyPlan;
import com.mirage.colonygovernor.plan.ColonyPlanEvaluator;
import com.mirage.colonygovernor.plan.ColonyPlanManager;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Politique de construction (v0.9.3) :
 * 1. Lance la construction/amelioration des batiments requis par l'etape active du ColonyPlan.
 * 2. Lance la construction de toute autre hutte posee au niveau 0 sans ordre de construction.
 * 3. Remonte la priorite des ordres de construction (IWorkOrder) non reclames selon le ColonyPlan.
 * 4. Assigne chaque Builder libre au WorkOrder non reclame le plus proche/prioritaire.
 * 5. Reequilibre les WorkOrders empiles en file d'attente sur un Builder occupe vers tout autre Builder libre.
 */
public class ConstructionPolicy implements GovernorPolicy {

    @Override
    public String id() {
        return "construction";
    }

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        ColonyPlan planConfig = ColonyPlanManager.activePlan();
        ColonyPlanEvaluator.PlanProgress progress = ColonyPlanEvaluator.evaluate(colony);
        int maxBuilderLevel = ColonyFacade.highestBuilderLevel(colony);
        Set<BlockPos> proposedPositions = new HashSet<>();
        List<GovernorAction> actions = new ArrayList<>();

        runSafe("stageUpgrades", () ->
                evaluateStageUpgrades(colony, planConfig, progress, maxBuilderLevel, proposedPositions, actions));
        runSafe("unbuiltBuildings", () ->
                evaluateUnbuiltBuildings(colony, planConfig, maxBuilderLevel, proposedPositions, actions));
        runSafe("workOrderPriorities", () ->
                evaluateWorkOrderPriorities(colony, planConfig, progress, actions));
        runSafe("builderAssignments", () ->
                evaluateBuilderAssignments(colony, planConfig, progress, actions));

        return actions;
    }

    private void evaluateStageUpgrades(IColony colony, ColonyPlan planConfig,
                                       ColonyPlanEvaluator.PlanProgress progress,
                                       int maxBuilderLevel,
                                       Set<BlockPos> proposedPositions,
                                       List<GovernorAction> actions) {
        if (progress.isComplete()) {
            return;
        }

        Map<BlockPos, IBuilding> buildings = colony.getServerBuildingManager().getBuildings();
        List<? extends String> excluded = GovernorConfig.SERVER.excludedBuildings.get();

        for (ColonyPlanEvaluator.GoalProgress gp : progress.currentStageGoals()) {
            if (gp.state() != ColonyPlanEvaluator.GoalState.UNBUILT) {
                continue;
            }
            ColonyPlan.Goal goal = gp.goal();

            for (Map.Entry<BlockPos, IBuilding> entry : buildings.entrySet()) {
                BlockPos pos = entry.getKey();
                IBuilding building = entry.getValue();
                if (building == null || proposedPositions.contains(pos) || isExcluded(building, excluded)) {
                    continue;
                }
                String schematic = building.getSchematicName();
                if (!ColonyPlan.matchesBuilding(goal.building(), schematic, building.getBuildingDisplayName())) {
                    continue;
                }
                if (building.isBuilt() && building.getBuildingLevel() >= goal.minLevel()) {
                    continue;
                }
                if (ColonyFacade.hasWorkOrderFor(colony, pos)) {
                    continue;
                }

                int currentLevel = Math.max(0, building.getBuildingLevel());
                int nextLevel = currentLevel + 1;
                GovernorProfile profile = GovernorProfile.fromColony(colony);
                if (!canBuildLevel(building, nextLevel, maxBuilderLevel)
                        || !StockTracker.hasMinimumStockForBuild(colony, building, nextLevel, profile)) {
                    continue;
                }

                proposedPositions.add(pos);
                Component buildingName = ColonyFacade.buildingDisplayName(building);
                int priority = planConfig.priorityForBuilding(schematic) + 20;

                Component title = Component.translatable(
                        "com.colonygovernor.policy.construct_title",
                        buildingName, currentLevel, nextLevel, pos.getX(), pos.getY(), pos.getZ()
                );
                Component target = Component.translatable(
                        "com.colonygovernor.policy.construct_target",
                        progress.currentStageName(), goal.minLevel()
                );
                Component reason = Component.translatable("com.colonygovernor.policy.construct_why");
                Component summary = Component.translatable(
                        "com.colonygovernor.policy.construct_summary",
                        buildingName, currentLevel, nextLevel, pos.getX(), pos.getY(), pos.getZ()
                );

                actions.add(new GovernorAction(
                        id(),
                        "upgrade:" + pos.asLong() + ":L" + nextLevel,
                        summary,
                        title,
                        target,
                        reason,
                        priority,
                        targetColony -> ColonyFacade.requestBuildingUpgrade(targetColony, pos)
                ));
                break;
            }
        }
    }

    /** Propose/lance la construction de toute autre hutte posee au niveau 0 sans WorkOrder. */
    private void evaluateUnbuiltBuildings(IColony colony, ColonyPlan planConfig,
                                          int maxBuilderLevel,
                                          Set<BlockPos> proposedPositions,
                                          List<GovernorAction> actions) {
        Map<BlockPos, IBuilding> buildings = colony.getServerBuildingManager().getBuildings();
        List<? extends String> excluded = GovernorConfig.SERVER.excludedBuildings.get();

        for (Map.Entry<BlockPos, IBuilding> entry : buildings.entrySet()) {
            BlockPos pos = entry.getKey();
            IBuilding building = entry.getValue();
            if (building == null || proposedPositions.contains(pos) || isExcluded(building, excluded)) {
                continue;
            }
            if (building.isBuilt() || building.getBuildingLevel() > 0) {
                continue;
            }
            if (ColonyFacade.hasWorkOrderFor(colony, pos)) {
                continue;
            }
            GovernorProfile profile = GovernorProfile.fromColony(colony);
            if (!canBuildLevel(building, 1, maxBuilderLevel)
                    || !StockTracker.hasMinimumStockForBuild(colony, building, 1, profile)) {
                continue;
            }

            proposedPositions.add(pos);
            String schematic = building.getSchematicName();
            Component buildingName = ColonyFacade.buildingDisplayName(building);
            int priority = planConfig.priorityForBuilding(schematic);

            Component title = Component.translatable(
                    "com.colonygovernor.policy.construct_title",
                    buildingName, 0, 1, pos.getX(), pos.getY(), pos.getZ()
            );
            Component target = Component.translatable("com.colonygovernor.policy.construct_placed_target");
            Component reason = Component.translatable(
                    "com.colonygovernor.policy.construct_placed_why",
                    Math.max(1, maxBuilderLevel)
            );
            Component summary = Component.translatable(
                    "com.colonygovernor.policy.construct_summary",
                    buildingName, 0, 1, pos.getX(), pos.getY(), pos.getZ()
            );

            actions.add(new GovernorAction(
                    id(),
                    "upgrade:" + pos.asLong() + ":L1",
                    summary,
                    title,
                    target,
                    reason,
                    priority,
                    targetColony -> ColonyFacade.requestBuildingUpgrade(targetColony, pos)
            ));
        }
    }

    private void evaluateWorkOrderPriorities(IColony colony, ColonyPlan planConfig,
                                             ColonyPlanEvaluator.PlanProgress progress,
                                             List<GovernorAction> actions) {
        Map<BlockPos, IBuilding> buildings = colony.getServerBuildingManager().getBuildings();
        Set<String> activeKeys = progress.activeStageBuildingKeys();
        String stageName = progress.isComplete() ? "Plan" : progress.currentStageName();

        for (IWorkOrder wo : ColonyFacade.workOrders(colony)) {
            if (wo == null || wo.isClaimed()) {
                continue;
            }
            BlockPos pos = wo.getLocation();
            if (pos == null) {
                continue;
            }
            IBuilding building = buildings.get(pos);
            if (building == null) {
                continue;
            }
            String schematic = building.getSchematicName();
            int targetPriority = computeWorkOrderPriority(planConfig, activeKeys, schematic);
            int currentPriority = wo.getPriority();

            if (targetPriority > currentPriority) {
                int workOrderId = wo.getID();
                Component buildingName = ColonyFacade.buildingDisplayName(building);

                Component title = Component.translatable(
                        "com.colonygovernor.policy.workorder_title",
                        buildingName, pos.getX(), pos.getY(), pos.getZ()
                );
                Component target = Component.translatable(
                        "com.colonygovernor.policy.workorder_target",
                        currentPriority, targetPriority
                );
                Component reason = Component.translatable(
                        "com.colonygovernor.policy.workorder_why", stageName
                );
                Component summary = Component.translatable(
                        "com.colonygovernor.policy.workorder_summary",
                        buildingName, currentPriority, targetPriority
                );

                actions.add(new GovernorAction(
                        id(),
                        "wo_prio:" + workOrderId + ":" + targetPriority,
                        summary,
                        title,
                        target,
                        reason,
                        planConfig.priorityForBuilding(schematic),
                        targetColony -> ColonyFacade.setWorkOrderPriority(targetColony, workOrderId, targetPriority)
                ));
            }
        }
    }

    /**
     * Assigne chaque Builder libre (hors mode manuel) :
     * 1. Aux WorkOrders non reclames (en choisissant le Builder libre le plus proche compatible).
     * 2. Aux WorkOrders empiles en attente sur un autre Builder deja occupe (reequilibrage).
     */
    private void evaluateBuilderAssignments(IColony colony, ColonyPlan planConfig,
                                            ColonyPlanEvaluator.PlanProgress progress,
                                            List<GovernorAction> actions) {
        List<FreeBuilder> freeBuilders = new ArrayList<>(ColonyFacade.findFreeBuilders(colony));
        if (freeBuilders.isEmpty()) {
            return;
        }

        Map<BlockPos, IBuilding> buildings = colony.getServerBuildingManager().getBuildings();
        Set<String> activeKeys = progress.activeStageBuildingKeys();

        // 1. WorkOrders non reclames
        List<IServerWorkOrder> unclaimed = new ArrayList<>();
        for (IServerWorkOrder wo : ColonyFacade.workOrders(colony)) {
            if (wo != null && !wo.isClaimed() && wo.getLocation() != null) {
                unclaimed.add(wo);
            }
        }
        unclaimed.sort(Comparator.comparingInt((IServerWorkOrder wo) -> {
            IBuilding b = buildings.get(wo.getLocation());
            String schematic = b != null ? b.getSchematicName() : null;
            return computeWorkOrderPriority(planConfig, activeKeys, schematic) * 10 + wo.getPriority();
        }).reversed());

        for (IServerWorkOrder wo : unclaimed) {
            if (freeBuilders.isEmpty()) {
                return;
            }
            FreeBuilder chosen = pickNearestCompatible(colony, freeBuilders, wo);
            if (chosen == null) {
                continue;
            }
            freeBuilders.remove(chosen);

            BlockPos pos = wo.getLocation();
            IBuilding targetBuilding = buildings.get(pos);
            Component targetName = targetBuilding != null
                    ? ColonyFacade.buildingDisplayName(targetBuilding)
                    : wo.getDisplayName();
            int workOrderId = wo.getID();
            BlockPos builderPos = chosen.pos();

            Component title = Component.translatable(
                    "com.colonygovernor.policy.assign_builder_title",
                    targetName, pos.getX(), pos.getY(), pos.getZ()
            );
            Component target = Component.translatable(
                    "com.colonygovernor.policy.assign_builder_target",
                    chosen.displayName(), chosen.level()
            );
            Component reason = Component.translatable(
                    "com.colonygovernor.policy.assign_builder_why",
                    wo.getPriority()
            );
            Component summary = Component.translatable(
                    "com.colonygovernor.policy.assign_builder_summary",
                    chosen.displayName(), chosen.level(), targetName
            );

            int actionPriority = targetBuilding != null
                    ? planConfig.priorityForBuilding(targetBuilding.getSchematicName()) + 10
                    : 60;

            actions.add(new GovernorAction(
                    id(),
                    "assign_builder:" + workOrderId + ":" + builderPos.asLong(),
                    summary,
                    title,
                    target,
                    reason,
                    actionPriority,
                    targetColony -> ColonyFacade.assignBuilderToWorkOrder(targetColony, workOrderId, builderPos)
            ));
        }

        // 2. Reequilibrage : si des Builders sont encore libres, reprendre les chantiers en file sur un Builder occupe
        if (freeBuilders.isEmpty()) {
            return;
        }
        List<IServerWorkOrder> queued = ColonyFacade.findQueuedWorkOrdersOnBusyBuilders(colony);
        for (IServerWorkOrder wo : queued) {
            if (freeBuilders.isEmpty()) {
                break;
            }
            if (wo.getLocation() == null) {
                continue;
            }
            FreeBuilder chosen = pickNearestCompatible(colony, freeBuilders, wo);
            if (chosen == null) {
                continue;
            }
            freeBuilders.remove(chosen);

            BlockPos pos = wo.getLocation();
            IBuilding targetBuilding = buildings.get(pos);
            Component targetName = targetBuilding != null
                    ? ColonyFacade.buildingDisplayName(targetBuilding)
                    : wo.getDisplayName();
            int workOrderId = wo.getID();
            BlockPos builderPos = chosen.pos();

            actions.add(new GovernorAction(
                    id(),
                    "rebalance_builder:" + workOrderId + ":" + builderPos.asLong(),
                    Component.translatable("com.colonygovernor.policy.rebalance_builder_summary",
                            targetName, chosen.displayName(), chosen.level()),
                    Component.translatable("com.colonygovernor.policy.rebalance_builder_title",
                            targetName, pos.getX(), pos.getY(), pos.getZ()),
                    Component.translatable("com.colonygovernor.policy.rebalance_builder_target",
                            chosen.displayName(), chosen.level()),
                    Component.translatable("com.colonygovernor.policy.rebalance_builder_why"),
                    85,
                    targetColony -> ColonyFacade.reassignBuilderToWorkOrder(targetColony, workOrderId, builderPos)
            ));
        }
    }

    private static FreeBuilder pickNearestCompatible(IColony colony, List<FreeBuilder> candidates, IServerWorkOrder wo) {
        BlockPos targetPos = wo.getLocation();
        FreeBuilder best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (FreeBuilder fb : candidates) {
            if (!ColonyFacade.canBuilderHandle(colony, fb.building(), wo)) {
                continue;
            }
            double d = targetPos != null ? fb.pos().distSqr(targetPos) : 0.0;
            if (best == null || d < bestDistSq) {
                bestDistSq = d;
                best = fb;
            }
        }
        return best;
    }

    private static void runSafe(String step, Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException e) {
            ColonyGovernorMod.LOGGER.error("[Colony Governor] ConstructionPolicy step '{}' failed", step, e);
        }
    }

    /** Une Cabane de Batisseur L0 peut se construire elle-meme ; tout autre batiment exige un Batisseur >= nextLevel. */
    private static boolean canBuildLevel(IBuilding building, int nextLevel, int maxBuilderLevel) {
        if (nextLevel <= 1
                && (ColonyFacade.isBuilderBuilding(building)
                || ColonyPlan.matchesBuilding("builder", building.getSchematicName(), building.getBuildingDisplayName()))) {
            return true;
        }
        return maxBuilderLevel >= nextLevel;
    }

    private static boolean isExcluded(IBuilding building, List<? extends String> excluded) {
        String rawName = building.getSchematicName();
        if (rawName == null) {
            return false;
        }
        String schematicName = rawName.toLowerCase(Locale.ROOT);
        return excluded.stream()
                .anyMatch(entry -> !entry.isBlank() && schematicName.contains(entry.toLowerCase(Locale.ROOT)));
    }

    /** Convertit la priorite du plan (50..100) sur l'echelle standard des WorkOrders MineColonies (1..10). */
    private static int computeWorkOrderPriority(ColonyPlan planConfig, Set<String> activeKeys, String schematic) {
        int base = planConfig.priorityForBuilding(schematic);
        if (schematic != null && !activeKeys.isEmpty()) {
            for (String key : activeKeys) {
                if (ColonyPlan.matchesBuilding(key, schematic, null)) {
                    base += 15;
                    break;
                }
            }
        }
        if (base >= 100) return 10;
        if (base >= 85) return 8;
        if (base >= 70) return 6;
        if (base >= 60) return 4;
        return 2;
    }
}
