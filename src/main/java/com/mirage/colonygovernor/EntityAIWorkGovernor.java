package com.mirage.colonygovernor;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.entity.ai.statemachine.AITarget;
import com.minecolonies.api.entity.ai.statemachine.states.AIWorkerState;
import com.minecolonies.api.entity.ai.statemachine.states.IAIState;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingTownHall;
import com.minecolonies.core.entity.ai.workers.AbstractEntityAIBasic;
import com.mirage.colonygovernor.core.GovernorEngine;
import org.jetbrains.annotations.NotNull;

public class EntityAIWorkGovernor extends AbstractEntityAIBasic<JobGovernor, BuildingTownHall> {
    private int workCooldown = 0;

    public EntityAIWorkGovernor(@NotNull JobGovernor job) {
        super(job);
        super.registerTargets(
                new AITarget<IAIState>(AIWorkerState.IDLE, () -> AIWorkerState.START_WORKING, 20),
                new AITarget<IAIState>(AIWorkerState.START_WORKING, this::doGovernorWork, 20)
        );
    }

    @Override
    public Class<BuildingTownHall> getExpectedBuildingClass() {
        return BuildingTownHall.class;
    }

    private IAIState doGovernorWork() {
        if (walkToBuilding()) {
            return getState();
        }

        workCooldown++;
        int interval = GovernorConfig.SERVER.workIntervalSeconds.get();
        if (workCooldown < interval) {
            return AIWorkerState.START_WORKING;
        }
        workCooldown = 0;

        IColony colony = building.getColony();
        if (colony != null) {
            int changes = GovernorEngine.runCycle(colony);
            if (changes > 0) {
                worker.getCitizenExperienceHandler().addExperience(changes * 1.0);
            }
        }

        return AIWorkerState.START_WORKING;
    }
}
