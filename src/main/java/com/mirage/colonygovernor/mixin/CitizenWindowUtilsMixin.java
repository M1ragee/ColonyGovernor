package com.mirage.colonygovernor.mixin;

import com.ldtteam.blockui.controls.Text;
import com.minecolonies.api.colony.ICitizenDataView;
import com.minecolonies.api.colony.IColonyView;
import com.minecolonies.core.client.gui.citizen.CitizenWindowUtils;
import com.minecolonies.core.client.gui.citizen.JobWindowCitizen;
import com.mirage.colonygovernor.client.ClientCoachingCache;
import com.mirage.colonygovernor.network.GovernorNetwork;
import com.mirage.colonygovernor.network.RequestStatePacket;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Affiche le bonus du Gouverneur sur l'onglet metier du citoyen (JobWindowCitizen)
 * directement apres CitizenWindowUtils.updateJobPage.
 */
@Mixin(value = CitizenWindowUtils.class, remap = false)
public abstract class CitizenWindowUtilsMixin {

    @Unique
    private static final String JOB_BADGE_ID = "colonygovernor_job_coaching_badge";

    @Inject(method = "updateJobPage", at = @At("TAIL"), require = 0)
    private static void colonygovernor$addJobBadge(ICitizenDataView citizen, JobWindowCitizen window, IColonyView colony, CallbackInfo ci) {
        if (citizen == null || window == null || colony == null) {
            return;
        }

        ResourceLocation dim = colony.getDimension().location();
        int colonyId = colony.getID();
        int citizenId = citizen.getId();
        String citizenName = citizen.getName() != null ? citizen.getName() : "";

        Text badge;
        if (window.findPaneByID(JOB_BADGE_ID) instanceof Text existing) {
            badge = existing;
        } else {
            badge = new Text();
            badge.setID(JOB_BADGE_ID);
            badge.setPosition(14, Math.max(8, window.getHeight() - 18));
            badge.setSize(Math.max(140, window.getWidth() - 28), 12);
            window.addChild(badge);
        }

        badge.setText(ClientCoachingCache.badgeComponent(dim, colonyId, citizenId, citizenName));
        ClientCoachingCache.trackActiveBadge(dim, colonyId, citizenId, citizenName, badge);
        GovernorNetwork.sendToServer(new RequestStatePacket(dim, colonyId));
    }
}
