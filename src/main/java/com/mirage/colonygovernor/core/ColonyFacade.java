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
import com.minecolonies.core.colony.buildings.modules.settings.BoolSetting;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingTownHall;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.GovernorManager;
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
 * Point d'entree unique vers l'API MineColonies pour la lecture de l'etat, les permissions, les messages
 * et le reglage d'embauche native. Si MineColonies change, c'est ici (et dans GovernorManager) qu'on adapte.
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

    // ------------------------------------------------------------------ embauche native de MineColonies
    //
    // MineColonies embauche seul : WorkerBuildingModule.onColonyTick appelle BuildingUtils.canAutoHire, vrai si
    //  - le module est en HiringMode.DEFAULT et le reglage de l'hotel de ville "Auto Worker Hiring" est actif, ou
    //  - le module est en HiringMode.AUTO.
    // Tant que c'est actif, les postes sont remplis AVANT le Gouverneur, qui ne voit alors rien a proposer.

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
        setting.trigger(); // inverse la valeur booleenne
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
