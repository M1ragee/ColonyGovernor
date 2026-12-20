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
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public class GovernorManager {

    /** Un module de batiment qui peut encore accueillir des travailleurs et que le Gouverneur a le droit de remplir. */
    public record Vacancy(BlockPos buildingPos, IBuilding building, IAssignsJob module, int free) {
    }

    public enum HireStatus {
        HIRED, NO_TOWN_HALL, NO_MODULE, TOWN_HALL_TOO_LOW, ALREADY_HIRED, NO_UNEMPLOYED
    }

    public record HireResult(HireStatus status, String citizenName, int requiredLevel) {
    }

    public enum FireStatus {
        FIRED, NO_TOWN_HALL, NONE_HIRED
    }

    public record FireResult(FireStatus status, String citizenName) {
    }

    // ------------------------------------------------------------------ autonomie

    public static AutonomyLevel getLevel(IColony colony) {
        if (colony.getWorld() instanceof ServerLevel serverLevel) {
            return GovernorSavedData.get(serverLevel).getLevel(colony);
        }
        return AutonomyLevel.OFF;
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
                if (ColonyFacade.setNativeAutoHiring(colony, false)) {
                    data.setNativeSuppressed(colony, true);
                    ColonyGovernorMod.LOGGER.info(
                            "[Colony Governor] ADVISE: MineColonies auto-hiring turned off for colony {}.", colony.getName());
                }
            }
            if (force) {
                int autoModules = ColonyFacade.countNativeAutoModules(colony);
                if (autoModules > 0) {
                    ColonyGovernorMod.LOGGER.warn(
                            "[Colony Governor] ADVISE: colony {} still has {} building module(s) set to HiringMode.AUTO; MineColonies will auto-hire those.",
                            colony.getName(), autoModules);
                }
            }
        } else if (data.isNativeSuppressed(colony)) {
            if (colony.getSettings() != null) {
                ColonyFacade.setNativeAutoHiring(colony, true);
                data.setNativeSuppressed(colony, false);
                ColonyGovernorMod.LOGGER.info(
                        "[Colony Governor] MineColonies auto-hiring restored for colony {}.", colony.getName());
            }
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

    // ------------------------------------------------------------------ poste de Gouverneur

    public static Optional<ICitizenData> getAssignedGovernor(IColony colony) {
        if (!colony.getServerBuildingManager().hasTownHall()) {
            return Optional.empty();
        }
        IBuilding townHall = colony.getServerBuildingManager().getTownHall();
        if (townHall == null) {
            return Optional.empty();
        }
        WorkerBuildingModule module = townHall.getModule(ModGovernorJobs.GOVERNOR_WORK_MODULE);
        if (module == null || module.getAssignedCitizen().isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(module.getAssignedCitizen().get(0));
    }

    /** Ne donne de l'XP au Gouverneur que si son entite citoyen est chargee et vivante. */
    public static void awardGovernorExperience(ICitizenData governor, int changes) {
        if (governor == null || changes <= 0) {
            return;
        }
        governor.getEntity().ifPresent(entity -> {
            if (entity.isAlive()) {
                entity.getCitizenExperienceHandler().addExperience(changes * 1.0);
            }
        });
    }

    public static HireResult hireGovernor(IColony colony) {
        if (!colony.getServerBuildingManager().hasTownHall()) {
            return new HireResult(HireStatus.NO_TOWN_HALL, null, 0);
        }

        IBuilding townHall = colony.getServerBuildingManager().getTownHall();
        WorkerBuildingModule module = townHall.getModule(ModGovernorJobs.GOVERNOR_WORK_MODULE);
        if (module == null) {
            return new HireResult(HireStatus.NO_MODULE, null, 0);
        }

        if (module.getModuleMax() <= 0) {
            return new HireResult(HireStatus.TOWN_HALL_TOO_LOW, null, GovernorConfig.SERVER.minTownHallLevel.get());
        }

        if (module.isFull()) {
            return new HireResult(HireStatus.ALREADY_HIRED, null, 0);
        }

        for (ICitizenData citizen : findUnemployed(colony)) {
            if (module.assignCitizen(citizen)) {
                return new HireResult(HireStatus.HIRED, citizen.getName(), 0);
            }
        }

        return new HireResult(HireStatus.NO_UNEMPLOYED, null, 0);
    }

    public static FireResult fireGovernor(IColony colony) {
        if (!colony.getServerBuildingManager().hasTownHall()) {
            return new FireResult(FireStatus.NO_TOWN_HALL, null);
        }

        IBuilding townHall = colony.getServerBuildingManager().getTownHall();
        WorkerBuildingModule module = townHall.getModule(ModGovernorJobs.GOVERNOR_WORK_MODULE);
        if (module == null || module.getAssignedCitizen().isEmpty()) {
            return new FireResult(FireStatus.NONE_HIRED, null);
        }

        ICitizenData current = module.getAssignedCitizen().get(0);
        module.removeCitizen(current);
        return new FireResult(FireStatus.FIRED, current.getName());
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
        String rawName = building.getSchematicName();
        if (rawName == null) {
            return false;
        }
        String schematicName = rawName.toLowerCase(Locale.ROOT);
        return excluded.stream()
                .anyMatch(entry -> !entry.isBlank() && schematicName.contains(entry.toLowerCase(Locale.ROOT)));
    }

    /** La Cabane de Batisseur peut embaucher des le niveau 0 afin de se construire elle-meme. */
    private static boolean isBuilderBuilding(IBuilding building) {
        String rawName = building.getSchematicName();
        return rawName != null && rawName.toLowerCase(Locale.ROOT).contains("builder");
    }

    private static boolean isEligibleBuilding(IBuilding building, List<? extends String> excluded) {
        if (building == null || building instanceof BuildingTownHall) {
            return false;
        }
        boolean built = building.isBuilt() && building.getBuildingLevel() > 0;
        if (!built && !isBuilderBuilding(building)) {
            return false;
        }
        return !isExcluded(building, excluded);
    }

    /** Le joueur a mis ce poste en embauche manuelle ou verrouillee : le Gouverneur n'y touche pas. */
    private static boolean canAutoHire(IAssignsJob module) {
        HiringMode mode = module.getHiringMode();
        return mode != HiringMode.MANUAL && mode != HiringMode.LOCKED;
    }

    public static List<Vacancy> findVacancies(IColony colony) {
        List<Vacancy> vacancies = new ArrayList<>();
        List<? extends String> excluded = GovernorConfig.SERVER.excludedBuildings.get();

        for (Map.Entry<BlockPos, IBuilding> entry : colony.getServerBuildingManager().getBuildings().entrySet()) {
            IBuilding building = entry.getValue();
            if (!isEligibleBuilding(building, excluded)) continue;

            for (IBuildingModule module : building.getModules()) {
                if (!(module instanceof IAssignsJob jobModule)) continue;
                if (jobModule.isFull() || !canAutoHire(jobModule)) continue;

                int free = jobModule.getModuleMax() - jobModule.getAssignedCitizen().size();
                if (free > 0) {
                    vacancies.add(new Vacancy(entry.getKey(), building, jobModule, free));
                }
            }
        }
        return vacancies;
    }

    // ------------------------------------------------------------------ action

    public static int assignToBuilding(IColony colony, BlockPos buildingPos) {
        IBuilding building = colony.getServerBuildingManager().getBuildings().get(buildingPos);
        List<? extends String> excluded = GovernorConfig.SERVER.excludedBuildings.get();
        if (!isEligibleBuilding(building, excluded)) {
            return 0;
        }

        List<ICitizenData> unemployed = findUnemployed(colony);
        if (unemployed.isEmpty()) {
            return 0;
        }

        return assignToBuildingModules(colony, building, unemployed);
    }

    public static int assignUnemployedCitizens(IColony colony) {
        List<ICitizenData> unemployed = findUnemployed(colony);
        if (unemployed.isEmpty()) return 0;

        List<? extends String> excluded = GovernorConfig.SERVER.excludedBuildings.get();
        int assignedCount = 0;

        for (IBuilding building : colony.getServerBuildingManager().getBuildings().values()) {
            if (unemployed.isEmpty()) break;
            if (!isEligibleBuilding(building, excluded)) continue;

            assignedCount += assignToBuildingModules(colony, building, unemployed);
        }

        return assignedCount;
    }

    private static int assignToBuildingModules(IColony colony, IBuilding building, List<ICitizenData> unemployed) {
        int assignedCount = 0;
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
        return assignedCount;
    }
}
