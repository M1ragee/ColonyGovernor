package com.mirage.colonygovernor;

import com.mojang.logging.LogUtils;
import com.mirage.colonygovernor.core.GovernorRuntime;
import com.mirage.colonygovernor.network.GovernorNetwork;
import com.mirage.colonygovernor.plan.ColonyPlanManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.AddReloadListenerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

@Mod(ColonyGovernorMod.MODID)
public class ColonyGovernorMod {
    public static final String MODID = "colonygovernor";
    public static final Logger LOGGER = LogUtils.getLogger();

    private final GovernorServerTicker serverTicker = new GovernorServerTicker();

    public ColonyGovernorMod(FMLJavaModLoadingContext context) {
        IEventBus modEventBus = context.getModEventBus();

        context.registerConfig(ModConfig.Type.SERVER, GovernorConfig.SERVER_SPEC);
        ModGovernorJobs.register(modEventBus);
        ModGovernorItems.register(modEventBus);
        modEventBus.addListener(this::onCommonSetup);

        MinecraftForge.EVENT_BUS.register(this);
        MinecraftForge.EVENT_BUS.register(new GovernorCommands());
        MinecraftForge.EVENT_BUS.register(serverTicker);

        LOGGER.info("Colony Governor v0.8 loaded successfully.");
    }

    private void onCommonSetup(final FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            GovernorNetwork.register();
            ModGovernorJobs.attachToTownHall();
            ModGovernorJobs.registerCitizenSounds();
        });
    }

    @SubscribeEvent
    public void onAddReloadListeners(AddReloadListenerEvent event) {
        event.addListener(new ColonyPlanManager());
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        GovernorRuntime.clear();
        com.mirage.colonygovernor.core.NotificationInbox.resetAll();
        com.mirage.colonygovernor.core.PassiveCoachingManager.resetAll();
        serverTicker.reset();
    }
}
