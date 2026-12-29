package com.mirage.colonygovernor;

import com.mojang.logging.LogUtils;
import com.mirage.colonygovernor.core.ArchitectPolicy;
import com.mirage.colonygovernor.core.BlueprintArchitect;
import com.mirage.colonygovernor.core.CitizenPulseMonitor;
import com.mirage.colonygovernor.core.ColonyDiagnostics;
import com.mirage.colonygovernor.core.ColonyDistricts;
import com.mirage.colonygovernor.core.FarmerFieldMonitor;
import com.mirage.colonygovernor.core.GovernorDoctrine;
import com.mirage.colonygovernor.core.GovernorQuestManager;
import com.mirage.colonygovernor.core.GovernorRuntime;
import com.mirage.colonygovernor.core.NotificationInbox;
import com.mirage.colonygovernor.core.OverloadBoostManager;
import com.mirage.colonygovernor.core.PassiveCoachingManager;
import com.mirage.colonygovernor.core.RecipeTeachingManager;
import com.mirage.colonygovernor.core.ResourceScrollReader;
import com.mirage.colonygovernor.core.RaidCrisisManager;
import com.mirage.colonygovernor.core.RoadBuilder;
import com.mirage.colonygovernor.core.UniversityResearchAdvisor;
import com.minecolonies.api.colony.requestsystem.StandardFactoryController;
import com.mirage.colonygovernor.core.GovernorRequestResolver;
import com.mirage.colonygovernor.core.GovernorRequestResolverFactory;
import com.mirage.colonygovernor.core.GovernorWorkshopQueue;
import com.mirage.colonygovernor.core.StarterWorkshopPolicy;
import com.mirage.colonygovernor.core.StockReliefPolicy;
import com.mirage.colonygovernor.network.GovernorNetwork;
import com.mirage.colonygovernor.plan.ColonyPlanManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.AddReloadListenerEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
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
        ModGovernorEffects.register(modEventBus);
        modEventBus.addListener(this::onCommonSetup);

        MinecraftForge.EVENT_BUS.register(this);
        MinecraftForge.EVENT_BUS.register(new GovernorCommands());
        MinecraftForge.EVENT_BUS.register(serverTicker);

        LOGGER.info("Colony Governor v1.6.5 loaded successfully.");
    }

    private void onCommonSetup(final FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            GovernorNetwork.register();
            ModGovernorJobs.attachToTownHall();
            ModGovernorJobs.registerCitizenSounds();
            try {
                StandardFactoryController.getInstance().registerNewFactory(new GovernorRequestResolverFactory());
            } catch (RuntimeException e) {
                LOGGER.warn("[Colony Governor] GovernorRequestResolverFactory registration note: {}", e.getMessage());
            }
        });
    }

    @SubscribeEvent
    public void onAddReloadListeners(AddReloadListenerEvent event) {
        event.addListener(new ColonyPlanManager());
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            ColonyDistricts.tickPreviews(event.getServer());
        }
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        PassiveCoachingManager.revertAllColonies();
        var mgr = com.minecolonies.api.IMinecoloniesAPI.getInstance().getColonyManager();
        if (mgr != null) {
            for (var col : mgr.getAllColonies()) {
                GovernorWorkshopQueue.refundColonyOnStopping(col);
            }
        }
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        GovernorRuntime.clear();
        NotificationInbox.resetAll();
        PassiveCoachingManager.resetAll();
        ArchitectPolicy.resetAll();
        GovernorQuestManager.resetAll();
        BlueprintArchitect.clearCache();
        BlueprintArchitect.resetClaimSettings();
        OverloadBoostManager.resetAll();
        CitizenPulseMonitor.resetAll();
        ColonyDiagnostics.resetLogs();
        GovernorDoctrine.resetAll();
        ColonyDistricts.resetAll();
        ResourceScrollReader.resetAll();
        RecipeTeachingManager.resetCache();
        StarterWorkshopPolicy.resetAll();
        GovernorWorkshopQueue.refundAllOnShutdown();
        GovernorRequestResolver.resetAll();
        StockReliefPolicy.resetAll();
        RaidCrisisManager.resetAll();
        UniversityResearchAdvisor.resetAll();
        FarmerFieldMonitor.resetAll();
        RoadBuilder.resetAll();
        GovernorSavedData.clearLoadedCache();
        serverTicker.reset();
    }
}
