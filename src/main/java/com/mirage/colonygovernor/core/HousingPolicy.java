package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.ColonyFacade.RehomeSuggestion;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Politique de logement (mode ADVISE en v0.7) :
 * Propose de rapprocher un citoyen de son lieu de travail lorsqu'une maison plus proche a de la place.
 */
public class HousingPolicy implements GovernorPolicy {

    @Override
    public String id() {
        return "housing";
    }

    @Override
    public boolean adviseOnly() {
        return true;
    }

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        GovernorProfile profile = GovernorProfile.fromColony(colony);
        double minGain = profile.smartHousingMatching() ? 8.0 : 20.0;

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
                    52,
                    targetColony -> ColonyFacade.applyRehome(targetColony, s.citizenId(), s.targetHomePos())
            ));
        }
        return actions;
    }
}
