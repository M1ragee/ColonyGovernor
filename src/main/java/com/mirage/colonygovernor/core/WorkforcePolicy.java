package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.GovernorManager;
import net.minecraft.network.chat.Component;

import java.util.List;

/** Premiere politique : affecter les citoyens sans emploi aux postes vacants. */
public class WorkforcePolicy implements GovernorPolicy {

    @Override
    public String id() {
        return "workforce";
    }

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        if (state.unemployed() <= 0 || state.vacantSlots() <= 0) {
            return List.of();
        }

        int count = Math.min(state.unemployed(), state.vacantSlots());
        String where = String.join(", ", GovernorManager.findVacancies(colony).stream()
                .map(vacancy -> vacancy.building().getBuildingDisplayName())
                .distinct()
                .limit(4)
                .toList());

        return List.of(new GovernorAction(
                id(),
                "assign",
                Component.translatable("com.colonygovernor.policy.workforce", count, where),
                50,
                GovernorManager::assignUnemployedCitizens
        ));
    }
}
