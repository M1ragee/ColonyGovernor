package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.workorders.IWorkOrder;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.plan.ColonyPlan;
import com.mirage.colonygovernor.plan.ColonyPlanEvaluator;
import com.mirage.colonygovernor.plan.ColonyPlanManager;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Politique de construction (mode ADVISE uniquement en v0.5-B) :
 * 1. Propose de lancer la construction/amelioration des batiments requis par l'etape active du ColonyPlan.
 * 2. Propose aussi de construire toute autre hutte posee au niveau 0 sans ordre de construction.
 * 3. Propose de remonter la priorite des ordres de construction (IWorkOrder) non reclames selon le ColonyPlan.
 */
public class ConstructionPolicy implements GovernorPolicy {

    @Override
    public String id() {
        return "construction";
    }

    @Override
    public boolean adviseOnly() {
        return true;
    }

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        ColonyPlan planConfig = ColonyPlanManager.activePlan();
        ColonyPlanEvaluator.PlanProgress progress = ColonyPlanEvaluator.evaluate(colony);
        int maxBuilderLevel = ColonyFacade.highestBuilderLevel(colony);
        Set<BlockPos> proposedPositions = new HashSet<>();
        List<GovernorAction> actions = new ArrayList<>();

        evaluateStageUpgrades(colony, planConfig, progress, maxBuilderLevel, proposedPositions, actions);
        evaluateUnbuiltBuildings(colony, planConfig, maxBuilderLevel, proposedPositions, actions);
        evaluateWorkOrderPriorities(colony, planConfig, progress, actions);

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
                if (!canBuildLevel(building, nextLevel, maxBuilderLevel)) {
                    continue;
                }

                proposedPositions.add(pos);
                Component buildingName = displayNameOf(building);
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
                break; // Un seul batiment propose par objectif de l'etape
            }
        }
    }

    /** Propose de construire toute autre hutte posee au niveau 0 dans la colonie qui n'a pas encore de WorkOrder. */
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
            if (!canBuildLevel(building, 1, maxBuilderLevel)) {
                continue;
            }

            proposedPositions.add(pos);
            String schematic = building.getSchematicName();
            Component buildingName = displayNameOf(building);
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
                Component buildingName = displayNameOf(building);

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

    /** Une Cabane de Batisseur L0 peut se construire elle-meme ; tout autre batiment exige un Batisseur >= nextLevel. */
    private static boolean canBuildLevel(IBuilding building, int nextLevel, int maxBuilderLevel) {
        if (nextLevel <= 1
                && ColonyPlan.matchesBuilding("builder", building.getSchematicName(), building.getBuildingDisplayName())) {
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

    private static Component displayNameOf(IBuilding building) {
        String rawName = building.getBuildingDisplayName();
        if (rawName != null && !rawName.isBlank()) {
            return Component.translatable(rawName);
        }
        String schematic = building.getSchematicName();
        return Component.literal(schematic != null ? schematic : "?");
    }
}
