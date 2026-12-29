package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.ColonyFacade.RehomeSuggestion;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Politique de logement de proximite (v1.4) :
 * Rapproche les travailleurs de leur lieu de travail lorsqu'une maison plus proche a un lit libre.
 * - En mode CONSEIL : cree une proposition claire avec le gain de distance.
 * - En mode AUTO : reloge automatiquement (si le gain est significatif et hors raid), sans toucher aux emplois.
 */
public class HousingPolicy implements GovernorPolicy {

    @Override
    public String id() {
        return "housing";
    }

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        if (RaidCrisisManager.isUnderRaid(colony)) {
            return List.of();
        }
        GovernorProfile profile = GovernorProfile.fromColony(colony);
        double minGain = profile.smartHousingMatching() ? 16.0 : 24.0;

        List<RehomeSuggestion> suggestions = ColonyFacade.rehomeSuggestions(colony, minGain, 3);
        if (suggestions.isEmpty()) {
            return List.of();
        }

        List<GovernorAction> actions = new ArrayList<>();
        for (RehomeSuggestion s : suggestions) {
            String oldDist = String.format(Locale.ROOT, "%.0f", s.oldDistance());
            String newDist = String.format(Locale.ROOT, "%.0f", s.newDistance());
            String gain = String.format(Locale.ROOT, "%.0f", s.oldDistance() - s.newDistance());

            Component title = Component.translatable(
                    "com.colonygovernor.policy.housing_title",
                    s.citizenName(), s.targetHomeName(), gain
            );
            Component target = Component.translatable(
                    "com.colonygovernor.policy.housing_target",
                    s.workBuildingName()
            );
            Component reason = Component.translatable(
                    "com.colonygovernor.policy.housing_why",
                    oldDist, newDist
            );
            Component summary = Component.translatable(
                    "com.colonygovernor.policy.housing_summary",
                    s.citizenName(), s.targetHomeName(), oldDist, newDist
            );

            actions.add(new GovernorAction(
                    id(),
                    "rehome:" + s.citizenId() + ":" + s.targetHomePos().asLong(),
                    summary,
                    title,
                    target,
                    reason,
                    56,
                    targetColony -> ColonyFacade.applyRehome(targetColony, s.citizenId(), s.targetHomePos())
            ));
        }
        return actions;
    }
}
