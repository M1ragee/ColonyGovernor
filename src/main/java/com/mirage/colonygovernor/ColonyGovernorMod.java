package com.mirage.colonygovernor;

import com.mojang.logging.LogUtils;
import com.mirage.colonygovernor.core.GovernorRuntime;
import net.minecraftforge.common.MinecraftForge;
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

    public ColonyGovernorMod(FMLJavaModLoadingContext context) {
        IEventBus modEventBus = context.getModEventBus();

        context.registerConfig(ModConfig.Type.SERVER, GovernorConfig.SERVER_SPEC);
        ModGovernorJobs.register(modEventBus);
        modEventBus.addListener(this::onCommonSetup);

        MinecraftForge.EVENT_BUS.register(this);
        MinecraftForge.EVENT_BUS.register(new GovernorCommands());

        LOGGER.info("Colony Governor v0.2 loaded successfully.");
    }

    private void onCommonSetup(final FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            ModGovernorJobs.attachToTownHall();
            ModGovernorJobs.registerCitizenSounds();
        });
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        GovernorRuntime.clear();
    }
}
