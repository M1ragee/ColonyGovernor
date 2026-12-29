package com.mirage.colonygovernor;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.HiringMode;
import com.minecolonies.api.colony.buildings.ModBuildings;
import com.minecolonies.api.colony.buildings.registry.BuildingEntry;
import com.minecolonies.api.colony.jobs.registry.JobEntry;
import com.minecolonies.api.entity.citizen.Skill;
import com.minecolonies.api.sounds.ModSoundEvents;
import com.minecolonies.core.colony.buildings.modules.WorkerBuildingModule;
import com.minecolonies.core.colony.buildings.moduleviews.WorkerBuildingModuleView;
import com.minecolonies.core.colony.jobs.views.DefaultJobView;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.RegistryObject;

public class ModGovernorJobs {
    public static final DeferredRegister<JobEntry> JOBS =
            DeferredRegister.create(ResourceLocation.fromNamespaceAndPath("minecolonies", "jobs"), ColonyGovernorMod.MODID);

    public static final RegistryObject<JobEntry> GOVERNOR = JOBS.register("governor", () ->
            new JobEntry.Builder()
                    .setJobProducer(JobGovernor::new)
                    .setJobViewProducer(() -> DefaultJobView::new)
                    .setRegistryName(ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "governor"))
                    .createJobEntry()
    );

    public static final BuildingEntry.ModuleProducer<WorkerBuildingModule, WorkerBuildingModuleView> GOVERNOR_WORK_MODULE =
            new BuildingEntry.ModuleProducer<>(
                    "governor_work",
                    () -> {
                        WorkerBuildingModule module = new WorkerBuildingModule(
                                GOVERNOR.get(),
                                // Ne PAS utiliser Skill.Intelligence ici (ni en principale ni en secondaire) :
                                // ses getComplimentary()/getAdverse() renvoient null -> NPE onglet job citoyen.
                                Skill.Knowledge,
                                Skill.Adaptability,
                                false,
                                building -> building.getBuildingLevel() >= GovernorConfig.SERVER.minTownHallLevel.get() ? 1 : 0
                        ) {
                            @Override
                            public void onColonyTick(IColony colony) {
                                // Empeche l'embauche automatique native de MineColonies sur le Gouverneur :
                                // le joueur doit nommer lui-meme son citoyen et choisir son style.
                                if (getHiringMode() != HiringMode.MANUAL) {
                                    setHiringMode(HiringMode.MANUAL);
                                }
                                super.onColonyTick(colony);
                            }
                        };
                        module.setHiringMode(HiringMode.MANUAL);
                        return module;
                    },
                    () -> WorkerBuildingModuleView::new
            );

    public static void register(IEventBus modEventBus) {
        JOBS.register(modEventBus);
    }

    public static void attachToTownHall() {
        if (ModBuildings.townHall != null && ModBuildings.townHall.isPresent()) {
            BuildingEntry townHallEntry = ModBuildings.townHall.get();
            if (!townHallEntry.getModuleProducers().contains(GOVERNOR_WORK_MODULE)) {
                townHallEntry.getModuleProducers().add(GOVERNOR_WORK_MODULE);
                ColonyGovernorMod.LOGGER.info("[Colony Governor] Attached Governor job (manual hiring) to Town Hall.");
            }
        }
    }

    /**
     * Enregistre les sons citoyens pour le job "governor" (reutilise "unemployed" pour eviter le NPE SoundUtils).
     */
    public static void registerCitizenSounds() {
        final String key = GOVERNOR.getId().getPath();
        final var sounds = ModSoundEvents.CITIZEN_SOUND_EVENTS;
        final var fallback = sounds.get("unemployed");
        if (fallback == null) {
            ColonyGovernorMod.LOGGER.warn("[Colony Governor] No 'unemployed' citizen sounds found; Governor will have no sounds.");
            return;
        }
        if (sounds.putIfAbsent(key, fallback) == null) {
            ColonyGovernorMod.LOGGER.info("[Colony Governor] Registered citizen sounds for job '{}'.", key);
        }
    }
}
