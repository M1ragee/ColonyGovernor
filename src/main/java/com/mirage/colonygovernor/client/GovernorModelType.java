package com.mirage.colonygovernor.client;

import com.minecolonies.api.client.render.modeltype.CitizenModel;
import com.minecolonies.api.client.render.modeltype.IModelType;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.JobGovernor;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.resources.ResourceLocation;

/**
 * Apparence dediee du Gouverneur (homme et femme) enregistree dans IModelTypeRegistry.
 * Construit son propre CitizenModel avec un maillage 64x64 a 2 couches (compatibilite exacte
 * avec nos textures 64x64, sans deformation due au format 128x64 des modeles MineColonies).
 */
public final class GovernorModelType implements IModelType {

    private static final ResourceLocation MALE_TEX =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/entity/citizen/governor_male.png");
    private static final ResourceLocation FEMALE_TEX =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/entity/citizen/governor_female.png");

    private CitizenModel<AbstractEntityCitizen> maleModel;
    private CitizenModel<AbstractEntityCitizen> femaleModel;

    @Override
    public ResourceLocation getName() {
        return JobGovernor.GOVERNOR_MODEL_ID;
    }

    @Override
    public ResourceLocation getTexture(AbstractEntityCitizen entity) {
        if (entity != null && entity.isFemale()) {
            return FEMALE_TEX;
        }
        return MALE_TEX;
    }

    @Override
    public CitizenModel<AbstractEntityCitizen> getMaleModel() {
        if (maleModel == null) {
            maleModel = new CitizenModel<>(createGovernorLayer().bakeRoot());
        }
        return maleModel;
    }

    @Override
    public CitizenModel<AbstractEntityCitizen> getFemaleModel() {
        if (femaleModel == null) {
            femaleModel = new CitizenModel<>(createGovernorLayer().bakeRoot());
        }
        return femaleModel;
    }

    /**
     * Maillage humanoide standard 64x64 a 2 couches (tete, chapeau, torse+veste, bras+manches, jambes+pans).
     */
    private static LayerDefinition createGovernorLayer() {
        MeshDefinition mesh = new MeshDefinition();
        PartDefinition root = mesh.getRoot();
        CubeDeformation outer = new CubeDeformation(0.25F);

        root.addOrReplaceChild("head",
                CubeListBuilder.create().texOffs(0, 0).addBox(-4.0F, -8.0F, -4.0F, 8.0F, 8.0F, 8.0F),
                PartPose.ZERO);

        root.addOrReplaceChild("hat",
                CubeListBuilder.create().texOffs(32, 0).addBox(-4.0F, -8.0F, -4.0F, 8.0F, 8.0F, 8.0F, new CubeDeformation(0.5F)),
                PartPose.ZERO);

        PartDefinition body = root.addOrReplaceChild("body",
                CubeListBuilder.create().texOffs(16, 16).addBox(-4.0F, 0.0F, -2.0F, 8.0F, 12.0F, 4.0F),
                PartPose.ZERO);
        body.addOrReplaceChild("jacket",
                CubeListBuilder.create().texOffs(16, 32).addBox(-4.0F, 0.0F, -2.0F, 8.0F, 12.0F, 4.0F, outer),
                PartPose.ZERO);

        PartDefinition rightArm = root.addOrReplaceChild("right_arm",
                CubeListBuilder.create().texOffs(40, 16).addBox(-3.0F, -2.0F, -2.0F, 4.0F, 12.0F, 4.0F),
                PartPose.offset(-5.0F, 2.0F, 0.0F));
        rightArm.addOrReplaceChild("right_sleeve",
                CubeListBuilder.create().texOffs(40, 32).addBox(-3.0F, -2.0F, -2.0F, 4.0F, 12.0F, 4.0F, outer),
                PartPose.ZERO);

        PartDefinition leftArm = root.addOrReplaceChild("left_arm",
                CubeListBuilder.create().texOffs(32, 48).addBox(-1.0F, -2.0F, -2.0F, 4.0F, 12.0F, 4.0F),
                PartPose.offset(5.0F, 2.0F, 0.0F));
        leftArm.addOrReplaceChild("left_sleeve",
                CubeListBuilder.create().texOffs(48, 48).addBox(-1.0F, -2.0F, -2.0F, 4.0F, 12.0F, 4.0F, outer),
                PartPose.ZERO);

        PartDefinition rightLeg = root.addOrReplaceChild("right_leg",
                CubeListBuilder.create().texOffs(0, 16).addBox(-2.0F, 0.0F, -2.0F, 4.0F, 12.0F, 4.0F),
                PartPose.offset(-1.9F, 12.0F, 0.0F));
        rightLeg.addOrReplaceChild("right_pants",
                CubeListBuilder.create().texOffs(0, 32).addBox(-2.0F, 0.0F, -2.0F, 4.0F, 12.0F, 4.0F, outer),
                PartPose.ZERO);

        PartDefinition leftLeg = root.addOrReplaceChild("left_leg",
                CubeListBuilder.create().texOffs(16, 48).addBox(-2.0F, 0.0F, -2.0F, 4.0F, 12.0F, 4.0F),
                PartPose.offset(1.9F, 12.0F, 0.0F));
        leftLeg.addOrReplaceChild("left_pants",
                CubeListBuilder.create().texOffs(0, 48).addBox(-2.0F, 0.0F, -2.0F, 4.0F, 12.0F, 4.0F, outer),
                PartPose.ZERO);

        return LayerDefinition.create(mesh, 64, 64);
    }
}
