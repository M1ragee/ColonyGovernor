package com.mirage.colonygovernor.core;

import com.minecolonies.api.IMinecoloniesAPI;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.HiringMode;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.AbstractBuildingModule;
import com.minecolonies.api.colony.buildings.modules.IAssignsJob;
import com.minecolonies.api.colony.buildings.modules.IBuildingModule;
import com.minecolonies.api.colony.managers.interfaces.ICitizenManager;
import com.minecolonies.api.colony.permissions.Action;
import com.minecolonies.api.colony.workorders.IWorkOrder;
import com.minecolonies.core.colony.buildings.modules.settings.BoolSetting;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingTownHall;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.GovernorManager;
import com.mirage.colonygovernor.plan.ColonyPlan;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Point d'entree unique vers l'API MineColonies pour la lecture de l'etat, les permissions, les messages,
 * les chantiers (IWorkOrder) et le reglage d'embauche native.
 */
public final class ColonyFacade {

    private ColonyFacade() {
    }

    /** Cle stable "dimension#id" : les ids de colonie sont propres a chaque dimension. */
    public static String keyOf(IColony colony) {
        return colony.getDimension().location() + "#" + colony.getID();
    }

    public static long gameTime(IColony colony) {
        return colony.getWorld() != null ? colony.getWorld().getGameTime() : 0L;
    }

    /** Retrouve une colonie cote serveur par sa dimension et son identifiant. */
    public static IColony colonyById(ResourceLocation dimensionId, int colonyId) {
        var manager = IMinecoloniesAPI.getInstance().getColonyManager();
        if (manager == null || dimensionId == null) {
            return null;
        }
        ResourceKey<Level> dimKey = ResourceKey.create(Registries.DIMENSION, dimensionId);
        return manager.getColonyByDimension(colonyId, dimKey);
    }

    /** Copie defensive de toutes les colonies connues du gestionnaire MineColonies. */
    public static List<IColony> allColonies() {
        var manager = IMinecoloniesAPI.getInstance().getColonyManager();
        if (manager == null) {
            return List.of();
        }
        return new ArrayList<>(manager.getAllColonies());
    }

    public static Set<String> activeColonyKeys() {
        Set<String> keys = new HashSet<>();
        for (IColony colony : allColonies()) {
            if (colony != null) {
                keys.add(keyOf(colony));
            }
        }
        return keys;
    }

    public static IColony colonyAt(ServerPlayer player) {
        return IMinecoloniesAPI.getInstance().getColonyManager().getIColony(player.level(), player.blockPosition());
    }

    public static boolean canManage(IColony colony, Player player) {
        return colony.getPermissions().hasPermission(player, Action.MANAGE_HUTS);
    }

    public static ColonyState snapshot(IColony colony) {
        ICitizenManager citizens = colony.getCitizenManager();
        int vacant = GovernorManager.findVacancies(colony).stream().mapToInt(GovernorManager.Vacancy::free).sum();
        return new ColonyState(
                colony.getID(),
                colony.getName(),
                citizens.getCurrentCitizenCount(),
                citizens.getMaxCitizens(),
                GovernorManager.findUnemployed(colony).size(),
                vacant,
                colony.getOverallHappiness(),
                colony.isColonyUnderAttack(),
                gameTime(colony)
        );
    }

    public static void notifyOfficers(IColony colony, Component message) {
        List<Player> recipients = colony.getMessagePlayerEntities();
        if (recipients.isEmpty()) {
            ColonyGovernorMod.LOGGER.info(
                    "[Colony Governor] Proposal created for colony {} but no officer is online to be notified; use /governor proposals.",
                    colony.getName());
            return;
        }
        for (Player player : recipients) {
            if (player instanceof ServerPlayer serverPlayer) {
                serverPlayer.sendSystemMessage(message);
            }
        }
    }

    // ------------------------------------------------------------------ chantiers (IWorkOrder)

    public static List<IWorkOrder> workOrders(IColony colony) {
        if (colony.getWorkManager() == null) {
            return List.of();
        }
        return new ArrayList<>(colony.getWorkManager().getWorkOrders().values());
    }

    public static boolean hasWorkOrderFor(IColony colony, BlockPos buildingPos) {
        if (buildingPos == null) {
            return false;
        }
        for (IWorkOrder wo : workOrders(colony)) {
            if (wo != null && buildingPos.equals(wo.getLocation())) {
                return true;
            }
        }
        return false;
    }

    /** Niveau le plus eleve parmi les Cabanes de Batisseur construites dans la colonie (0 si aucune). */
    public static int highestBuilderLevel(IColony colony) {
        int maxLevel = 0;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null || !b.isBuilt() || b.getBuildingLevel() <= 0) {
                continue;
            }
            if (ColonyPlan.matchesBuilding("builder", b.getSchematicName(), b.getBuildingDisplayName())) {
                maxLevel = Math.max(maxLevel, b.getBuildingLevel());
            }
        }
        return maxLevel;
    }

    /**
     * Demande la construction ou l'amelioration d'un batiment via IBuilding.requestUpgrade(Player, BlockPos).
     * Le second parametre est la position de la Cabane de Batisseur (ou BlockPos.ZERO pour choix automatique).
     * Exige au moins un officier en ligne.
     */
    public static int requestBuildingUpgrade(IColony colony, BlockPos buildingPos) {
        if (buildingPos == null || hasWorkOrderFor(colony, buildingPos)) {
            return 0;
        }
        IBuilding building = colony.getServerBuildingManager().getBuildings().get(buildingPos);
        if (building == null) {
            return 0;
        }
        Player officer = colony.getMessagePlayerEntities().stream().findFirst().orElse(null);
        if (officer == null) {
            ColonyGovernorMod.LOGGER.warn(
                    "[Colony Governor] Cannot request upgrade for {} in colony {}: no officer online.",
                    building.getSchematicName(), colony.getName());
            return 0;
        }
        BlockPos builderPos = findBuilderForUpgrade(colony, building, buildingPos);
        building.requestUpgrade(officer, builderPos);
        boolean created = hasWorkOrderFor(colony, buildingPos);
        if (!created) {
            ColonyGovernorMod.LOGGER.warn(
                    "[Colony Governor] requestUpgrade({}, builder={}) did not create a WorkOrder in colony {}.",
                    building.getSchematicName(), builderPos, colony.getName());
        }
        return created ? 1 : 0;
    }

    private static BlockPos findBuilderForUpgrade(IColony colony, IBuilding target, BlockPos targetPos) {
        if (ColonyPlan.matchesBuilding("builder", target.getSchematicName(), target.getBuildingDisplayName())
                && target.getBuildingLevel() == 0) {
            return targetPos;
        }
        int requiredLevel = Math.max(1, target.getBuildingLevel() + 1);
        BlockPos bestBuilder = null;
        int bestLevel = 0;
        for (var entry : colony.getServerBuildingManager().getBuildings().entrySet()) {
            IBuilding b = entry.getValue();
            if (b == null || !b.isBuilt() || b.getBuildingLevel() < requiredLevel) {
                continue;
            }
            if (ColonyPlan.matchesBuilding("builder", b.getSchematicName(), b.getBuildingDisplayName())) {
                int lvl = b.getBuildingLevel();
                if (lvl > bestLevel) {
                    bestLevel = lvl;
                    bestBuilder = entry.getKey();
                }
            }
        }
        return bestBuilder != null ? bestBuilder : BlockPos.ZERO;
    }

    public static int setWorkOrderPriority(IColony colony, int workOrderId, int priority) {
        for (IWorkOrder wo : workOrders(colony)) {
            if (wo != null && wo.getID() == workOrderId) {
                if (wo.getPriority() == priority) {
                    return 0;
                }
                wo.setPriority(priority);
                return 1;
            }
        }
        return 0;
    }

    // ------------------------------------------------------------------ embauche native de MineColonies

    /** Reglage "Auto Worker Hiring" de l'hotel de ville (vrai = MineColonies embauche seul). */
    public static boolean isNativeAutoHiring(IColony colony) {
        var settings = colony.getSettings();
        if (settings == null) {
            return false;
        }
        BoolSetting setting = settings.getSetting(BuildingTownHall.AUTO_HIRING_MODE);
        return setting != null && setting.getValue();
    }

    /** @return true si la valeur a change. */
    public static boolean setNativeAutoHiring(IColony colony, boolean enabled) {
        var settings = colony.getSettings();
        if (settings == null) {
            return false;
        }
        BoolSetting setting = settings.getSetting(BuildingTownHall.AUTO_HIRING_MODE);
        if (setting == null || setting.getValue() == enabled) {
            return false;
        }
        setting.trigger();
        if (settings instanceof AbstractBuildingModule module) {
            module.markDirty();
        }
        return true;
    }

    /** Nombre de postes regles sur "Automatic" par batiment : MineColonies les remplit seul quoi qu'il arrive. */
    public static int countNativeAutoModules(IColony colony) {
        int count = 0;
        for (IBuilding building : colony.getServerBuildingManager().getBuildings().values()) {
            for (IBuildingModule module : building.getModules()) {
                if (module instanceof IAssignsJob jobModule && jobModule.getHiringMode() == HiringMode.AUTO) {
                    count++;
                }
            }
        }
        return count;
    }
}
