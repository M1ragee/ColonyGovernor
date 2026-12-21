package com.mirage.colonygovernor.mixin;

import com.ldtteam.blockui.controls.Text;
import com.ldtteam.blockui.views.BOWindow;
import com.minecolonies.api.colony.ICitizenDataView;
import com.minecolonies.core.client.gui.citizen.AbstractWindowCitizen;
import com.minecolonies.core.client.gui.citizen.MainWindowCitizen;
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
 * Affiche le bonus actif du Gouverneur directement sur la fiche principale des stats du citoyen
 * (MainWindowCitizen), juste apres le chargement des competences par MineColonies.
 */
@Mixin(value = MainWindowCitizen.class, remap = false)
public abstract class MainWindowCitizenMixin extends AbstractWindowCitizen {

    @Unique
    private static final String MAIN_BADGE_ID = "colonygovernor_main_coaching_badge";

    protected MainWindowCitizenMixin(ICitizenDataView citizen, ResourceLocation resource) {
        super(citizen, resource);
    }

    @Inject(method = "onOpened", at = @At("TAIL"), require = 0)
    private void colonygovernor$addMainStatsBadge(CallbackInfo ci) {
        BOWindow window = (BOWindow) (Object) this;
        if (this.colony == null || this.citizen == null) {
            return;
        }

        ResourceLocation dim = this.colony.getDimension().location();
        int colonyId = this.colony.getID();
        int citizenId = this.citizen.getId();
        String citizenName = this.citizen.getName() != null ? this.citizen.getName() : "";

        Text badge;
        if (window.findPaneByID(MAIN_BADGE_ID) instanceof Text existing) {
            badge = existing;
        } else {
            badge = new Text();
            badge.setID(MAIN_BADGE_ID);
            badge.setPosition(14, Math.max(8, window.getHeight() - 18));
            badge.setSize(Math.max(140, window.getWidth() - 28), 12);
            window.addChild(badge);
        }

        badge.setText(ClientCoachingCache.badgeComponent(dim, colonyId, citizenId, citizenName));
        ClientCoachingCache.trackActiveBadge(dim, colonyId, citizenId, citizenName, badge);
        GovernorNetwork.sendToServer(new RequestStatePacket(dim, colonyId));
    }
}
