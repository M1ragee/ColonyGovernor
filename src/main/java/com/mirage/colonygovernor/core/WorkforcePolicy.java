package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.GovernorManager;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Premiere politique : affecter les citoyens sans emploi aux postes vacants (une action par batiment). */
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

        Map<BlockPos, Integer> freePerBuilding = new LinkedHashMap<>();
        Map<BlockPos, String> namePerBuilding = new LinkedHashMap<>();

        for (GovernorManager.Vacancy vacancy : GovernorManager.findVacancies(colony)) {
            BlockPos pos = vacancy.buildingPos();
            freePerBuilding.merge(pos, vacancy.free(), Integer::sum);
            namePerBuilding.putIfAbsent(pos, vacancy.building().getBuildingDisplayName());
        }

        List<GovernorAction> actions = new ArrayList<>();
        for (Map.Entry<BlockPos, Integer> entry : freePerBuilding.entrySet()) {
            BlockPos pos = entry.getKey();
            int count = Math.min(state.unemployed(), entry.getValue());
            String buildingName = namePerBuilding.get(pos);

            actions.add(new GovernorAction(
                    id(),
                    "building:" + pos.asLong(),
                    Component.translatable("com.colonygovernor.policy.workforce_building", count, buildingName),
                    50,
                    targetColony -> GovernorManager.assignToBuilding(targetColony, pos)
            ));
        }

        return actions;
    }
}
