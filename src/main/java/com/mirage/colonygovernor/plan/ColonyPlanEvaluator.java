package com.mirage.colonygovernor.plan;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.IAssignsJob;
import com.minecolonies.api.colony.buildings.modules.IBuildingModule;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Evalue en lecture seule l'avancement d'une colonie par rapport au ColonyPlan actif. */
public final class ColonyPlanEvaluator {

    public enum GoalState {
        DONE,
        MISSING,
        UNBUILT,
        UNSTAFFED
    }

    public record GoalProgress(ColonyPlan.Goal goal, GoalState state) {
        public boolean isDone() {
            return state == GoalState.DONE;
        }
    }

    public record PlanProgress(
            int completedStages,
            int totalStages,
            String currentStageName,
            String nextGoalSummary,
            List<GoalProgress> currentStageGoals,
            Set<String> activeStageBuildingKeys
    ) {
        public boolean isComplete() {
            return completedStages >= totalStages;
        }
    }

    private ColonyPlanEvaluator() {
    }

    public static PlanProgress evaluate(IColony colony) {
        ColonyPlan plan = ColonyPlanManager.activePlan();
        Collection<IBuilding> buildings = colony.getServerBuildingManager().getBuildings().values();

        int completed = 0;
        for (ColonyPlan.Stage stage : plan.stages()) {
            List<GoalProgress> goalProgresses = new ArrayList<>();
            boolean stageComplete = true;
            GoalProgress firstMissing = null;
            Set<String> activeKeys = new HashSet<>();

            for (ColonyPlan.Goal goal : stage.goals()) {
                GoalState state = checkGoal(buildings, goal);
                GoalProgress gp = new GoalProgress(goal, state);
                goalProgresses.add(gp);
                if (state != GoalState.DONE) {
                    stageComplete = false;
                    activeKeys.add(goal.building().toLowerCase(Locale.ROOT));
                    if (firstMissing == null) {
                        firstMissing = gp;
                    }
                }
            }

            if (stageComplete) {
                completed++;
            } else {
                String nextSummary = firstMissing != null ? formatNextGoal(firstMissing) : "";
                return new PlanProgress(
                        completed,
                        plan.stages().size(),
                        stage.name(),
                        nextSummary,
                        List.copyOf(goalProgresses),
                        Set.copyOf(activeKeys)
                );
            }
        }

        return new PlanProgress(
                completed,
                plan.stages().size(),
                "",
                "",
                List.of(),
                Set.of()
        );
    }

    private static GoalState checkGoal(Collection<IBuilding> buildings, ColonyPlan.Goal goal) {
        boolean foundAny = false;
        boolean foundBuiltEnough = false;

        for (IBuilding building : buildings) {
            if (building == null) {
                continue;
            }
            if (!ColonyPlan.matchesBuilding(goal.building(), building.getSchematicName(), building.getBuildingDisplayName())) {
                continue;
            }
            foundAny = true;

            if (building.isBuilt() && building.getBuildingLevel() >= goal.minLevel()) {
                foundBuiltEnough = true;
                if (!goal.requireStaffed() || hasAssignedWorker(building)) {
                    return GoalState.DONE;
                }
            }
        }

        if (!foundAny) {
            return GoalState.MISSING;
        }
        return foundBuiltEnough ? GoalState.UNSTAFFED : GoalState.UNBUILT;
    }

    private static boolean hasAssignedWorker(IBuilding building) {
        for (IBuildingModule module : building.getModules()) {
            if (module instanceof IAssignsJob jobModule && !jobModule.getAssignedCitizen().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static String formatNextGoal(GoalProgress gp) {
        ColonyPlan.Goal g = gp.goal();
        String suffix = switch (gp.state()) {
            case MISSING -> "missing";
            case UNBUILT -> "needs L" + g.minLevel();
            case UNSTAFFED -> "needs worker";
            case DONE -> "done";
        };
        return g.label() + " (" + suffix + ")";
    }
}
