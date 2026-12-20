package com.mirage.colonygovernor;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.HiringMode;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.IAssignsJob;
import com.minecolonies.api.colony.buildings.modules.IBuildingModule;
import com.minecolonies.api.entity.citizen.Skill;
import com.minecolonies.core.colony.buildings.modules.WorkerBuildingModule;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingTownHall;
import com.mirage.colonygovernor.core.AutonomyLevel;
import com.mirage.colonygovernor.core.ColonyFacade;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

public class GovernorManager {

    /** Un module de bâtiment qui peut encore accueillir des travailleurs et que le Gouverneur a le droit de remplir. */
    public record Vacancy(IBuilding building, IAssignsJob module, int free) {
    }

    // ------------------------------------------------------------------ autonomie

    public static AutonomyLevel getLevel(IColony colony) {
        if (colony.getWorld() instanceof ServerLevel serverLevel) {
            return GovernorSavedData.get(serverLevel).getLevel(colony);
        }
        return AutonomyLevel.AUTO;
    }

    public static void setLevel(IColony colony, AutonomyLevel level) {
        if (colony.getWorld() instanceof ServerLevel serverLevel) {
            GovernorSavedData data = GovernorSavedData.get(serverLevel);
            data.setLevel(colony, level);
            applyNativeHiringPolicy(colony, data, level, true);
        }
    }

    /** Appele a chaque cycle : garantit la coupure de l'embauche native en ADVISE sans la reimposer au joueur. */
    public static void syncNativeHiring(IColony colony) {
        if (colony.getWorld() instanceof ServerLevel serverLevel) {
            applyNativeHiringPolicy(colony, GovernorSavedData.get(serverLevel), getLevel(colony), false);
        }
    }

    /**
     * En ADVISE, MineColonies ne doit pas embaucher avant le Gouverneur : on coupe son reglage "Auto Worker Hiring"
     * (hotel de ville) et on s'en souvient pour le remettre en quittant ADVISE. Desactivable via takeOverNativeHiring.
     *
     * @param force vrai quand le joueur choisit le mode explicitement : on reapplique meme s'il avait rallume le reglage.
     */
    private static void applyNativeHiringPolicy(IColony colony, GovernorSavedData data, AutonomyLevel level, boolean force) {
        if (level == AutonomyLevel.ADVISE && GovernorConfig.SERVER.takeOverNativeHiring.get()) {
            if ((force || !data.isNativeSuppressed(colony)) && ColonyFacade.isNativeAutoHiring(colony)) {
                ColonyFacade.setNativeAutoHiring(colony, false);
                data.setNativeSuppressed(colony, true);
                ColonyGovernorMod.LOGGER.info(
                        "[Colony Governor] ADVISE: MineColonies auto-hiring turned off for colony {}.", colony.getName());
            }
        } else if (data.isNativeSuppressed(colony)) {
            ColonyFacade.setNativeAutoHiring(colony, true);
            data.setNativeSuppressed(colony, false);
            ColonyGovernorMod.LOGGER.info(
                    "[Colony Governor] MineColonies auto-hiring restored for colony {}.", colony.getName());
        }
    }

    public static boolean isEnabled(IColony colony) {
        return getLevel(colony) != AutonomyLevel.OFF;
    }

    /** OFF -> AUTO, sinon -> OFF. @return true si le Gouverneur est actif apres l'appel. */
    public static boolean toggleColony(IColony colony) {
        AutonomyLevel next = getLevel(colony) == AutonomyLevel.OFF ? AutonomyLevel.AUTO : AutonomyLevel.OFF;
        setLevel(colony, next);
        return next != AutonomyLevel.OFF;
    }

    // ------------------------------------------------------------------ lecture

    public static List<ICitizenData> findUnemployed(IColony colony) {
        List<ICitizenData> unemployed = new ArrayList<>();
        for (ICitizenData citizen : colony.getCitizenManager().getCitizens()) {
            if (citizen.getJob() == null && !citizen.isChild()) {
                unemployed.add(citizen);
            }
        }
        return unemployed;
    }

    private static boolean isExcluded(IBuilding building, List<? extends String> excluded) {
        String schematicName = building.getSchematicName().toLowerCase(Locale.ROOT);
        return excluded.stream()
                .anyMatch(entry -> !entry.isBlank() && schematicName.contains(entry.toLowerCase(Locale.ROOT)));
    }

    /** Le joueur a mis ce poste en embauche manuelle ou verrouillee : le Gouverneur n'y touche pas. */
    private static boolean canAutoHire(IAssignsJob module) {
        HiringMode mode = module.getHiringMode();
        return mode != HiringMode.MANUAL && mode != HiringMode.LOCKED;
    }

    public static List<Vacancy> findVacancies(IColony colony) {
        List<Vacancy> vacancies = new ArrayList<>();
        List<? extends String> excluded = GovernorConfig.SERVER.excludedBuildings.get();

        for (IBuilding building : colony.getServerBuildingManager().getBuildings().values()) {
            if (building instanceof BuildingTownHall || isExcluded(building, excluded)) continue;

            for (IBuildingModule module : building.getModules()) {
                if (!(module instanceof IAssignsJob jobModule)) continue;
                if (jobModule.isFull() || !canAutoHire(jobModule)) continue;

                int free = jobModule.getModuleMax() - jobModule.getAssignedCitizen().size();
                if (free > 0) {
                    vacancies.add(new Vacancy(building, jobModule, free));
                }
            }
        }
        return vacancies;
    }

    // ------------------------------------------------------------------ action

    public static int assignUnemployedCitizens(IColony colony) {
        List<ICitizenData> unemployed = findUnemployed(colony);
        if (unemployed.isEmpty()) return 0;

        List<? extends String> excluded = GovernorConfig.SERVER.excludedBuildings.get();
        int assignedCount = 0;

        for (IBuilding building : colony.getServerBuildingManager().getBuildings().values()) {
            if (unemployed.isEmpty()) break;
            if (building instanceof BuildingTownHall || isExcluded(building, excluded)) continue;

            for (IBuildingModule module : building.getModules()) {
                if (unemployed.isEmpty()) break;
                if (!(module instanceof IAssignsJob jobModule)) continue;
                if (jobModule.isFull() || !canAutoHire(jobModule)) continue;

                Skill primarySkill = (jobModule instanceof WorkerBuildingModule workerModule)
                        ? workerModule.getPrimarySkill()
                        : null;

                unemployed.sort(Comparator.comparingInt((ICitizenData c) ->
                        primarySkill != null ? c.getCitizenSkillHandler().getLevel(primarySkill) : 0
                ).reversed());

                Iterator<ICitizenData> it = unemployed.iterator();
                while (!jobModule.isFull() && it.hasNext()) {
                    ICitizenData candidate = it.next();
                    if (jobModule.assignCitizen(candidate)) {
                        it.remove();
                        assignedCount++;
                        ColonyGovernorMod.LOGGER.info(
                                "[Colony Governor] Assigned {} to {} (colony {})",
                                candidate.getName(),
                                building.getSchematicName(),
                                colony.getName()
                        );
                    }
                }
            }
        }

        return assignedCount;
    }
}
