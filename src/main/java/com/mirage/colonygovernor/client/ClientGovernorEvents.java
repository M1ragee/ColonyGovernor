package com.mirage.colonygovernor.client;

import com.minecolonies.api.client.render.modeltype.registry.IModelTypeRegistry;
import com.mojang.blaze3d.platform.InputConstants;
import com.mirage.colonygovernor.ColonyGovernorMod;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

/** Enregistrement client uniquement : skin du Gouverneur, raccourci clavier et nettoyage a la deconnexion. */
public final class ClientGovernorEvents {

    public static final KeyMapping OPEN_GOVERNOR_KEY = new KeyMapping(
            "key.colonygovernor.open_governor",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            InputConstants.KEY_G,
            "key.categories.colonygovernor"
    );

    private ClientGovernorEvents() {
    }

    @Mod.EventBusSubscriber(modid = ColonyGovernorMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class ModEvents {
        private ModEvents() {
        }

        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            event.enqueueWork(() -> {
                IModelTypeRegistry registry = IModelTypeRegistry.getInstance();
                if (registry != null) {
                    registry.register(new GovernorModelType());
                    ColonyGovernorMod.LOGGER.info("[Colony Governor] Registered custom Governor citizen skin (male/female).");
                }
            });
        }

        @SubscribeEvent
        public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
            event.register(OPEN_GOVERNOR_KEY);
        }
    }

    @Mod.EventBusSubscriber(modid = ColonyGovernorMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static final class ForgeEvents {
        private ForgeEvents() {
        }

        @SubscribeEvent
        public static void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END) {
                return;
            }
            while (OPEN_GOVERNOR_KEY.consumeClick()) {
                ClientGovernorBridge.tryOpenLastColony();
            }
        }

        @SubscribeEvent
        public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
            ClientGovernorBridge.clearLastColony();
        }
    }
}
