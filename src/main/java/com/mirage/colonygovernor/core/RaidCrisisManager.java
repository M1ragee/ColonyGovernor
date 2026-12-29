package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.managers.interfaces.IRaiderManager;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Items;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gestionnaire de crise Raid (v1.4) :
 * - Detecte les raids en cours (IRaiderManager.isRaided) et les raids imminents (willRaidTonight).
 * - Pendant un raid : met en pause l'expansion (poses/upgrades non urgents dans ArchitectPolicy)
 *   et cree une requisition d'urgence de rations si les stocks de nourriture sont critiques.
 * - A la fin d'un raid : signale le retour au calme et laisse FunctionalRepairPolicy verifier
 *   les degats strictement fonctionnels (lits, fours, racks, bloc de hutte).
 */
public final class RaidCrisisManager {

    private static final long POST_RAID_WINDOW_TICKS = 20L * 600L; // 10 minutes

    private static final Map<String, Boolean> LAST_RAID_STATE = new ConcurrentHashMap<>();
    private static final Map<String, Long> POST_RAID_UNTIL = new ConcurrentHashMap<>();

    private RaidCrisisManager() {
    }

    public static boolean isUnderRaid(IColony colony) {
        if (colony == null) {
            return false;
        }
        IRaiderManager rm = colony.getRaiderManager();
        return rm != null && rm.isRaided();
    }

    public static boolean isInPostRaidWindow(IColony colony) {
        if (colony == null) {
            return false;
        }
        Long until = POST_RAID_UNTIL.get(ColonyFacade.keyOf(colony));
        return until != null && ColonyFacade.gameTime(colony) <= until;
    }

    public static void monitor(IColony colony) {
        if (colony == null) {
            return;
        }
        IRaiderManager rm = colony.getRaiderManager();
        if (rm == null) {
            return;
        }
        String key = ColonyFacade.keyOf(colony);
        long now = ColonyFacade.gameTime(colony);
        boolean raidedNow = rm.isRaided();
        boolean raidedBefore = LAST_RAID_STATE.getOrDefault(key, false);
        LAST_RAID_STATE.put(key, raidedNow);

        if (raidedNow && !raidedBefore) {
            NotificationInbox.push(colony, "raid:active:" + (now / 1200L), Component.translatable(
                    "com.colonygovernor.alert.raid_started", colony.getName()
            ));
        } else if (!raidedNow && raidedBefore) {
            POST_RAID_UNTIL.put(key, now + POST_RAID_WINDOW_TICKS);
            NotificationInbox.push(colony, "raid:ended:" + (now / 1200L), Component.translatable(
                    "com.colonygovernor.alert.raid_ended", colony.getName()
            ));
        } else if (!raidedNow && rm.willRaidTonight()) {
            long dayIndex = now / 24000L;
            NotificationInbox.push(colony, "raid:tonight:" + dayIndex, Component.translatable(
                    "com.colonygovernor.alert.raid_tonight", colony.getName()
            ));
        }

        if (raidedNow) {
            ColonyDiagnostics.VitalsReport vitals = ColonyDiagnostics.inspectVitals(colony);
            int criticalFoodFloor = Math.max(16, vitals.citizens() * 2);
            if (vitals.foodStock() < criticalFoodFloor) {
                GovernorQuestManager.ensureRequisition(
                        colony,
                        "raid_supply:food",
                        Items.BREAD,
                        16,
                        Component.translatable("com.colonygovernor.quest.reason.raid_food")
                );
            }
        }
    }

    public static void resetAll() {
        LAST_RAID_STATE.clear();
        POST_RAID_UNTIL.clear();
    }
}
