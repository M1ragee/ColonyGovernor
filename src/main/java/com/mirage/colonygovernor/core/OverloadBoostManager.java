package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.mirage.colonygovernor.GovernorConfig;
import net.minecraft.network.chat.Component;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Boost automatique de vitesse (et Hate pour les Batisseurs) en cas de surcharge ou d'attaque.
 * La duree et la puissance (I -> II) augmentent avec INT/KNO du Gouverneur.
 */
public final class OverloadBoostManager {

    public record BoostStatus(int boostedWorkers, String reasonKey, int amplifier) {
        public static final BoostStatus NONE = new BoostStatus(0, "", 0);
    }

    private static final Map<String, BoostStatus> LAST_STATUS = new ConcurrentHashMap<>();

    private OverloadBoostManager() {
    }

    public static BoostStatus lastStatus(IColony colony) {
        return LAST_STATUS.getOrDefault(ColonyFacade.keyOf(colony), BoostStatus.NONE);
    }

    public static void resetAll() {
        LAST_STATUS.clear();
    }

    public static int applyIfOverloaded(IColony colony, GovernorProfile profile) {
        String key = ColonyFacade.keyOf(colony);
        if (GovernorConfig.SERVER_SPEC.isLoaded() && !GovernorConfig.SERVER.enableOverloadBoost.get()) {
            LAST_STATUS.put(key, BoostStatus.NONE);
            return 0;
        }

        ColonyDiagnostics.CourierReport couriers = ColonyDiagnostics.inspectCouriers(colony);
        ColonyDiagnostics.BuilderReport builders = ColonyDiagnostics.inspectBuilders(colony);
        ColonyDiagnostics.VitalsReport vitals = ColonyDiagnostics.inspectVitals(colony);

        boolean boostCouriers = couriers.isOverloaded();
        boolean boostBuilders = "com.colonygovernor.gui.diag.builder_overloaded".equals(builders.statusKey());
        boolean boostGuards = vitals.underAttack();

        if (!boostCouriers && !boostBuilders && !boostGuards) {
            LAST_STATUS.put(key, BoostStatus.NONE);
            return 0;
        }

        int statSum = profile != null ? (profile.intelligence() + profile.knowledge()) : 2;
        int durationSec = Math.min(60, 20 + statSum / 5);
        int amplifier = statSum >= 100 ? 1 : 0;

        int total = 0;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!ColonyFacade.isBuiltAndActive(b) || b.getAllAssignedCitizen().isEmpty()) {
                continue;
            }
            if (boostCouriers && (ColonyFacade.isCourierBuilding(b) || ColonyFacade.isWarehouseBuilding(b))) {
                total += ColonyFacade.boostWorkerEffects(colony, b.getPosition(), durationSec, amplifier, false);
            } else if (boostBuilders && ColonyFacade.isBuilderBuilding(b)) {
                total += ColonyFacade.boostWorkerEffects(colony, b.getPosition(), durationSec, amplifier, true);
            } else if (boostGuards && ColonyFacade.isGuardBuilding(b)) {
                total += ColonyFacade.boostWorkerEffects(colony, b.getPosition(), durationSec, amplifier, false);
            }
        }

        String reasonKey = boostGuards
                ? "com.colonygovernor.boost.reason.attack"
                : (boostCouriers && boostBuilders
                ? "com.colonygovernor.boost.reason.both"
                : (boostCouriers ? "com.colonygovernor.boost.reason.couriers" : "com.colonygovernor.boost.reason.builders"));

        LAST_STATUS.put(key, new BoostStatus(total, reasonKey, amplifier));
        if (total > 0) {
            NotificationInbox.push(colony, "boost:" + reasonKey, Component.translatable(
                    "com.colonygovernor.msg.overload_boost",
                    colony.getName(), total, amplifier + 1, Component.translatable(reasonKey)
            ));
        }
        return total;
    }
}
