package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.mirage.colonygovernor.plan.ColonyPlanEvaluator;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Politique d'impulsion de production (mode ADVISE en v0.7) :
 * Propose d'appliquer un bonus temporaire (Speed) au travailleur d'un batiment actif
 * du plan lorsqu'un blocage logistique ou une faible tendance de stock est detecte.
 */
public class ProductionBoostPolicy implements GovernorPolicy {

    @Override
    public String id() {
        return "production_boost";
    }

    @Override
    public boolean adviseOnly() {
        return true;
    }

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        GovernorProfile profile = GovernorProfile.fromColony(colony);
        ColonyFacade.BlockerSummary blockers = ColonyFacade.inspectBlockers(colony, 5);
        StockTracker.Snapshot stock = StockTracker.sample(colony);

        boolean lowWood = stock.rate(StockTracker.Category.WOOD) < 0.5 && stock.count(StockTracker.Category.WOOD) < 64;
        boolean lowStone = stock.rate(StockTracker.Category.STONE) < 0.5 && stock.count(StockTracker.Category.STONE) < 64;
        if (blockers.totalBlocked() == 0 && !lowWood && !lowStone) {
            return List.of();
        }

        Set<String> activeKeys = ColonyPlanEvaluator.evaluate(colony).activeStageBuildingKeys();
        List<GovernorAction> actions = new ArrayList<>();

        for (var entry : colony.getServerBuildingManager().getBuildings().entrySet()) {
            BlockPos pos = entry.getKey();
            IBuilding building = entry.getValue();
            if (building == null || !building.isBuilt() || building.getAllAssignedCitizen().isEmpty()) {
                continue;
            }
            String schematic = building.getSchematicName();
            String lower = schematic != null ? schematic.toLowerCase(Locale.ROOT) : "";

            boolean matchesNeed = false;
            String shortageLabel = "";
            if (lowWood && (lower.contains("lumberjack") || lower.contains("forester"))) {
                matchesNeed = true;
                shortageLabel = "Wood";
            } else if (lowStone && lower.contains("miner")) {
                matchesNeed = true;
                shortageLabel = "Stone";
            } else if (!activeKeys.isEmpty()) {
                for (String key : activeKeys) {
                    if (com.mirage.colonygovernor.plan.ColonyPlan.matchesBuilding(key, schematic, null)) {
                        matchesNeed = true;
                        shortageLabel = "Plan stage";
                        break;
                    }
                }
            }
            if (!matchesNeed) {
                continue;
            }

            Component name = ColonyFacade.buildingDisplayName(building);
            int duration = profile.boostDurationSeconds();
            int intel = profile.intelligence();

            Component title = Component.translatable(
                    "com.colonygovernor.policy.boost_title", name, intel
            );
            Component target = Component.translatable(
                    "com.colonygovernor.policy.boost_target", shortageLabel
            );
            Component reason = Component.translatable(
                    "com.colonygovernor.policy.boost_why", duration
            );
            Component summary = Component.translatable(
                    "com.colonygovernor.policy.boost_summary", name, shortageLabel, intel
            );

            actions.add(new GovernorAction(
                    id(),
                    "boost:" + pos.asLong(),
                    summary,
                    title,
                    target,
                    reason,
                    58,
                    targetColony -> ColonyFacade.boostWorkerForBuilding(targetColony, pos, duration)
            ));
            if (actions.size() >= 2) {
                break;
            }
        }
        return actions;
    }
}
