package com.mirage.colonygovernor.mixin;

import com.ldtteam.blockui.controls.ButtonImage;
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
 * Affiche le bonus de coaching ET les vraies icones de potion du Gouverneur
 * (Elan du Gouverneur + Vitesse + Hate, zero particule en jeu) directement sur la fiche
 * du citoyen (MainWindowCitizen) lors d'un clic droit. Cliquer sur une icone affiche le detail/duree.
 */
@Mixin(value = MainWindowCitizen.class, remap = false)
public abstract class MainWindowCitizenMixin extends AbstractWindowCitizen {

    @Unique
    private static final String MAIN_BADGE_ID = "colonygovernor_main_coaching_badge";
    @Unique
    private static final String ICON_BOON_ID = "colonygovernor_fx_boon";
    @Unique
    private static final String ICON_SPEED_ID = "colonygovernor_fx_speed";
    @Unique
    private static final String ICON_HASTE_ID = "colonygovernor_fx_haste";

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

        int winW = window.getWidth();
        int winH = window.getHeight();

        Text badge;
        if (window.findPaneByID(MAIN_BADGE_ID) instanceof Text existing) {
            badge = existing;
        } else {
            badge = new Text();
            badge.setID(MAIN_BADGE_ID);
            badge.setPosition(14, Math.max(8, winH - 18));
            badge.setSize(Math.max(120, winW - 86), 12);
            window.addChild(badge);
        }

        int iconY = Math.max(6, winH - 21);
        ButtonImage boonIcon = colonygovernor$ensureIcon(window, ICON_BOON_ID, Math.max(136, winW - 68), iconY, dim, colonyId);
        ButtonImage speedIcon = colonygovernor$ensureIcon(window, ICON_SPEED_ID, Math.max(154, winW - 50), iconY, dim, colonyId);
        ButtonImage hasteIcon = colonygovernor$ensureIcon(window, ICON_HASTE_ID, Math.max(172, winW - 32), iconY, dim, colonyId);

        badge.setText(ClientCoachingCache.badgeComponent(dim, colonyId, citizenId, citizenName));
        ClientCoachingCache.trackActiveBadge(dim, colonyId, citizenId, citizenName, badge);
        ClientCoachingCache.trackPotionIcons(boonIcon, speedIcon, hasteIcon);
        ClientCoachingCache.applyIconsState(dim, colonyId, citizenId, boonIcon, speedIcon, hasteIcon);

        GovernorNetwork.sendToServer(new RequestStatePacket(dim, colonyId));
    }

    @Unique
    private ButtonImage colonygovernor$ensureIcon(
            BOWindow window, String id, int x, int y, ResourceLocation dim, int colonyId) {
        ButtonImage icon;
        if (window.findPaneByID(id) instanceof ButtonImage existing) {
            icon = existing;
        } else {
            icon = new ButtonImage();
            icon.setID(id);
            icon.setPosition(x, y);
            icon.setSize(16, 16);
            icon.setVisible(false);
            window.addChild(icon);
        }
        icon.setHandler(btn -> ClientCoachingCache.toggleBoostDetail(dim, colonyId));
        return icon;
    }
}
