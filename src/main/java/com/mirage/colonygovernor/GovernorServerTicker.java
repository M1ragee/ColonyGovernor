package com.mirage.colonygovernor;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.core.GovernorEngine;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.Optional;

/**
 * Execute periodiquement les cycles du Gouverneur cote serveur pour toutes les colonies ayant un Gouverneur
 * assigne, sans dependre du chargement du chunk ni de l'etat de l'entite du citoyen.
 */
public class GovernorServerTicker {
    private int tickCounter = 0;

    public void reset() {
        tickCounter = 0;
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        if (!GovernorConfig.SERVER_SPEC.isLoaded()) {
            return;
        }

        tickCounter++;
        int intervalTicks = GovernorConfig.SERVER.workIntervalSeconds.get() * 20;
        if (tickCounter < intervalTicks) {
            return;
        }
        tickCounter = 0;

        for (IColony colony : ColonyFacade.allColonies()) {
            if (colony == null || !(colony.getWorld() instanceof ServerLevel)) {
                continue;
            }
            try {
                Optional<ICitizenData> governor = GovernorManager.getAssignedGovernor(colony);
                if (governor.isEmpty()) {
                    continue;
                }
                int changes = GovernorEngine.runCycle(colony);
                if (changes > 0) {
                    GovernorManager.awardGovernorExperience(governor.get(), changes);
                }
            } catch (RuntimeException e) {
                ColonyGovernorMod.LOGGER.error(
                        "[Colony Governor] Server tick cycle failed for colony {}",
                        colony.getName(), e);
            }
        }
    }
}
