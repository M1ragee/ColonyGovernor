package com.mirage.colonygovernor;

import com.minecolonies.api.client.render.modeltype.ModModelTypes;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.core.colony.jobs.AbstractJob;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

public class JobGovernor extends AbstractJob<EntityAIWorkGovernor, JobGovernor> {

    public JobGovernor(ICitizenData entity) {
        super(entity);
    }

    @Override
    public EntityAIWorkGovernor generateAI() {
        return new EntityAIWorkGovernor(this);
    }

    @NotNull
    @Override
    public ResourceLocation getModel() {
        return ModModelTypes.CITIZEN_ID;
    }
}
