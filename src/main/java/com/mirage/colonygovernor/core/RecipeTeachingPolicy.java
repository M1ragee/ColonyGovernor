package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.GovernorConfig;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Politique d'apprentissage automatique des recettes (v1.0) :
 * - Lit les objets demandes par les ouvriers bloques et par le Resource Scroll des Batisseurs.
 * - Si un artisan construit est compatible et a un slot libre -> propose/apprend la recette.
 * - Si ses slots sont pleins -> propose d'ameliorer le batiment de l'artisan.
 */
public final class RecipeTeachingPolicy implements GovernorPolicy {

    @Override
    public String id() {
        return "recipe_teach";
    }

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        if (GovernorConfig.SERVER_SPEC.isLoaded() && !GovernorConfig.SERVER.enableAutoRecipeTeaching.get()) {
            return List.of();
        }
        if (!(colony.getWorld() instanceof ServerLevel level)) {
            return List.of();
        }

        GovernorTools.ToolSet tools = GovernorTools.inspect(colony);
        Set<Item> neededItems = new HashSet<>();

        for (ColonyDiagnostics.LocatedBlocker lb : ColonyDiagnostics.inspectLocatedBlockers(colony, tools.maxBlockedScan())) {
            Item item = ProductionChainAnalyzer.resolveItemFromDescription(lb.itemDescription().getString());
            if (item != null) {
                neededItems.add(item);
            }
        }
        for (ResourceScrollReader.MissingMaterial mm : ResourceScrollReader.lastMissing(colony)) {
            if (mm.resolvedItem() != null) {
                neededItems.add(mm.resolvedItem());
            }
        }

        List<GovernorAction> actions = new ArrayList<>();
        int maxBuilderLevel = ColonyFacade.highestBuilderLevel(colony);

        for (Item item : neededItems) {
            Optional<RecipeTeachingManager.TeachCandidate> opt = RecipeTeachingManager.findTeachCandidate(colony, level, item);
            if (opt.isEmpty()) {
                continue;
            }
            RecipeTeachingManager.TeachCandidate c = opt.get();

            if (!c.needsUpgrade()) {
                actions.add(new GovernorAction(
                        id(),
                        "teach:" + c.buildingPos().asLong() + ":" + c.outputName(),
                        Component.translatable("com.colonygovernor.policy.teach_recipe_summary", c.outputName(), c.buildingName()),
                        Component.translatable("com.colonygovernor.policy.teach_recipe_title", c.outputName(), c.buildingName()),
                        Component.translatable("com.colonygovernor.policy.teach_recipe_target", c.buildingName(), c.currentLevel()),
                        Component.translatable("com.colonygovernor.policy.teach_recipe_why"),
                        80,
                        col -> RecipeTeachingManager.teach(col, c)
                ));
            } else if (c.currentLevel() < 5 && (c.currentLevel() + 1) <= maxBuilderLevel
                    && !ColonyFacade.hasWorkOrderFor(colony, c.buildingPos())) {
                int cur = c.currentLevel();
                int next = cur + 1;
                actions.add(new GovernorAction(
                        id(),
                        "upgrade_artisan:" + c.buildingPos().asLong() + ":" + next,
                        Component.translatable("com.colonygovernor.policy.upgrade_artisan_summary", c.buildingName(), cur, next, c.outputName()),
                        Component.translatable("com.colonygovernor.policy.upgrade_artisan_title", c.buildingName(), cur, next),
                        Component.translatable("com.colonygovernor.policy.upgrade_artisan_target", c.outputName()),
                        Component.translatable("com.colonygovernor.policy.upgrade_artisan_why"),
                        74,
                        col -> ColonyFacade.requestBuildingUpgrade(col, c.buildingPos())
                ));
            }
            if (actions.size() >= 3) {
                break;
            }
        }
        return actions;
    }
}
