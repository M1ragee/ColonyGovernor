package com.mirage.colonygovernor.mixin;

import com.ldtteam.blockui.controls.ButtonImage;
import com.ldtteam.blockui.views.BOWindow;
import com.minecolonies.api.colony.IColonyView;
import com.minecolonies.core.client.gui.townhall.WindowMainPage;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingTownHall;
import com.mirage.colonygovernor.client.WindowGovernor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = WindowMainPage.class, remap = false)
public abstract class TownHallWindowMixin {

    @Unique
    private static final String GOVERNOR_BTN_ID = "colonygovernor_manage_btn";

    @Unique
    private BuildingTownHall.View colonygovernor$townHallView;

    @Inject(method = "<init>", at = @At("TAIL"), require = 0)
    private void colonygovernor$captureTownHallView(BuildingTownHall.View building, CallbackInfo ci) {
        this.colonygovernor$townHallView = building;
    }

    @Inject(method = "onOpened", at = @At("TAIL"), require = 0)
    private void colonygovernor$addGovernorButton(CallbackInfo ci) {
        BOWindow window = (BOWindow) (Object) this;
        if (window.findPaneByID(GOVERNOR_BTN_ID) != null || colonygovernor$townHallView == null) {
            return;
        }

        IColonyView colony = colonygovernor$townHallView.getColony();
        if (colony == null) {
            return;
        }

        int btnWidth = 90;
        int btnHeight = 20;
        int posX = Math.max(12, window.getWidth() - btnWidth - 18);
        int posY = Math.max(12, window.getHeight() - btnHeight - 22);

        ButtonImage button = new ButtonImage();
        button.setID(GOVERNOR_BTN_ID);
        button.setSize(btnWidth, btnHeight);
        button.setPosition(posX, posY);
        button.setImage(ResourceLocation.fromNamespaceAndPath(
                "minecolonies",
                "textures/gui/builderhut/builder_button_medium_large.png"
        ), false);
        button.setText(Component.translatable("com.colonygovernor.gui.manage_governor"));
        button.setHandler(btn -> new WindowGovernor(
                colony.getDimension().location(),
                colony.getID(),
                colony.getName()
        ).open());

        window.addChild(button);
    }
}
