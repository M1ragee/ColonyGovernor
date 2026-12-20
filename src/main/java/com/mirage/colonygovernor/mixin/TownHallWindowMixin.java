package com.mirage.colonygovernor.mixin;

import com.ldtteam.blockui.controls.ButtonImage;
import com.ldtteam.blockui.views.BOWindow;
import com.minecolonies.api.colony.buildings.views.IBuildingView;
import com.minecolonies.core.client.gui.WindowHireWorker;
import com.minecolonies.core.client.gui.townhall.WindowMainPage;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Field;

@Mixin(value = WindowMainPage.class, remap = false)
public abstract class TownHallWindowMixin {

    @Unique
    private static final String GOVERNOR_BTN_ID = "colonygovernor_hire_btn";

    @Inject(method = "onOpened", at = @At("TAIL"))
    private void colonygovernor$addGovernorButton(CallbackInfo ci) {
        BOWindow window = (BOWindow) (Object) this;
        if (window.findPaneByID(GOVERNOR_BTN_ID) != null) {
            return;
        }

        IBuildingView townHallView = colonygovernor$findBuildingView(this);
        if (townHallView == null) {
            return;
        }

        // Anchored to bottom-right inside the Town Hall main page to avoid overlapping top headers/tabs.
        int btnWidth = 116;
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
        button.setHandler(btn -> new WindowHireWorker(
                townHallView.getColony(),
                townHallView.getPosition()
        ).open());

        window.addChild(button);
    }

    @Unique
    private static IBuildingView colonygovernor$findBuildingView(Object target) {
        Class<?> current = target.getClass();
        while (current != null && current != Object.class) {
            for (Field field : current.getDeclaredFields()) {
                if (IBuildingView.class.isAssignableFrom(field.getType())) {
                    try {
                        field.setAccessible(true);
                        Object value = field.get(target);
                        if (value instanceof IBuildingView view) {
                            return view;
                        }
                    } catch (IllegalAccessException ignored) {
                    }
                }
            }
            current = current.getSuperclass();
        }
        return null;
    }
}
