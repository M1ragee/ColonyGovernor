package com.mirage.colonygovernor;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.core.colony.jobs.AbstractJob;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

public class JobGovernor extends AbstractJob<EntityAIWorkGovernor, JobGovernor> {

    public static final ResourceLocation GOVERNOR_MODEL_ID =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "governor");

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
        return GOVERNOR_MODEL_ID;
    }
}
