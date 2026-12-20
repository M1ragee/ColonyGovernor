package com.mirage.colonygovernor;

import com.minecolonies.api.entity.ai.statemachine.AITarget;
import com.minecolonies.api.entity.ai.statemachine.states.AIWorkerState;
import com.minecolonies.api.entity.ai.statemachine.states.IAIState;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingTownHall;
import com.minecolonies.core.entity.ai.workers.AbstractEntityAIBasic;
import org.jetbrains.annotations.NotNull;

/**
 * IA du citoyen Gouverneur : le maintient a son poste a l'Hotel de Ville.
 * Les cycles de gestion (GovernorEngine.runCycle) sont executes par GovernorServerTicker
 * afin de fonctionner meme si le chunk est decharge et sans risque de double execution.
 */
public class EntityAIWorkGovernor extends AbstractEntityAIBasic<JobGovernor, BuildingTownHall> {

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
        return AIWorkerState.START_WORKING;
    }
}
