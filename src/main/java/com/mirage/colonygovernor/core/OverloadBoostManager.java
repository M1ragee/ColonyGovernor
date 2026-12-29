package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.GovernorManager;
import com.mirage.colonygovernor.GovernorSavedData;
import com.mirage.colonygovernor.ModGovernorEffects;
import net.minecraft.network.chat.Component;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Boost de vitesse et Hate indexe sur les stats (INT + KNO) du Gouverneur (v1.5.1) :
 * - Applique l'effet dedie ModGovernorEffects.GOVERNOR_BOON + Vitesse / Hate avec
 *   visible = false (ZERO particule en jeu) et showIcon = true (icones visibles sur la fiche citoyen).
 * - Paliers (INT + KNO) / 2 : 1..29 Novice, 30..59 Confirme, 60..89 Expert, 90..98 Maitre.
 * - 99/99 (Age d'or) : boost PERMANENT sur tous les travailleurs actifs (renouvele chaque cycle).
 */
public final class OverloadBoostManager {

    public record BoostStatus(int boostedWorkers, String reasonKey, int amplifier, boolean permanent) {
        public static final BoostStatus NONE = new BoostStatus(0, "", 0, false);
    }

    public record CitizenBoost(
            int citizenId,
            int speedAmp,
            int hasteAmp,
            boolean permanent,
            int durationSeconds,
            String reasonKey
    ) {
    }

    private static final Map<String, Boolean> ENABLED = new ConcurrentHashMap<>();
    private static final Map<String, BoostStatus> LAST_STATUS = new ConcurrentHashMap<>();
    private static final Map<String, List<CitizenBoost>> ACTIVE_BOOSTS = new ConcurrentHashMap<>();

    private OverloadBoostManager() {
    }

    private static boolean defaultEnabled() {
        return !GovernorConfig.SERVER_SPEC.isLoaded() || GovernorConfig.SERVER.enableOverloadBoost.get();
    }

    public static boolean isEnabled(IColony colony) {
        if (colony == null) {
            return defaultEnabled();
        }
        return ENABLED.getOrDefault(ColonyFacade.keyOf(colony), defaultEnabled());
    }

    public static void setEnabled(IColony colony, boolean enabled) {
        if (colony == null) {
            return;
        }
        String key = ColonyFacade.keyOf(colony);
        ENABLED.put(key, enabled);
        if (!enabled) {
            LAST_STATUS.put(key, BoostStatus.NONE);
            ACTIVE_BOOSTS.put(key, List.of());
        }
    }

    public static boolean toggle(IColony colony) {
        boolean next = !isEnabled(colony);
        setEnabled(colony, next);
        GovernorSavedData.saveColonySettings(colony);
        return next;
    }

    public static BoostStatus lastStatus(IColony colony) {
        return LAST_STATUS.getOrDefault(ColonyFacade.keyOf(colony), BoostStatus.NONE);
    }

    public static List<CitizenBoost> activeCitizenBoosts(IColony colony) {
        if (colony == null) {
            return List.of();
        }
        return ACTIVE_BOOSTS.getOrDefault(ColonyFacade.keyOf(colony), List.of());
    }

    public static void resetAll() {
        ENABLED.clear();
        LAST_STATUS.clear();
        ACTIVE_BOOSTS.clear();
    }

    public static int applyIfOverloaded(IColony colony, GovernorProfile profile) {
        if (colony == null) {
            return 0;
        }
        String key = ColonyFacade.keyOf(colony);
        if (!isEnabled(colony)) {
            LAST_STATUS.put(key, BoostStatus.NONE);
            ACTIVE_BOOSTS.put(key, List.of());
            return 0;
        }

        Optional<ICitizenData> govOpt = GovernorManager.getAssignedGovernor(colony);
        int governorId = govOpt.map(ICitizenData::getId).orElse(-1);

        ColonyDiagnostics.CourierReport couriers = ColonyDiagnostics.inspectCouriers(colony);
        ColonyDiagnostics.BuilderReport builders = ColonyDiagnostics.inspectBuilders(colony);
        ColonyDiagnostics.VitalsReport vitals = ColonyDiagnostics.inspectVitals(colony);

        boolean boostCouriers = couriers.isOverloaded();
        boolean boostBuilders = "com.colonygovernor.gui.diag.builder_overloaded".equals(builders.statusKey());
        boolean boostGuards = vitals.underAttack() || RaidCrisisManager.isUnderRaid(colony);
        boolean boostFood = vitals.citizens() >= 6 && vitals.foodStock() < vitals.citizens() * 4;
        boolean anyCrisis = boostCouriers || boostBuilders || boostGuards;

        int intel = profile != null ? profile.intelligence() : 1;
        int know = profile != null ? profile.knowledge() : 1;
        int avg = (intel + know) / 2;
        boolean isGoldenAge = intel >= 99 && know >= 99;

        List<CitizenBoost> appliedList = new ArrayList<>();

        // =========================================================================
        // PALIER ULTIME 99 / 99 : BOOST PERMANENT SUR TOUS LES TRAVAILLEURS ACTIFS
        // =========================================================================
        if (isGoldenAge) {
            int interval = GovernorConfig.SERVER_SPEC.isLoaded() ? GovernorConfig.SERVER.workIntervalSeconds.get() : 15;
            int durationSec = Math.max(45, interval + 25);
            int amp = anyCrisis ? 1 : 0;
            String reasonKey = anyCrisis
                    ? "com.colonygovernor.boost.reason.permanent_crisis"
                    : "com.colonygovernor.boost.reason.permanent";

            if (colony.getCitizenManager() != null) {
                for (ICitizenData citizen : colony.getCitizenManager().getCitizens()) {
                    if (citizen == null || citizen.getId() == governorId) {
                        continue;
                    }
                    IBuilding work = citizen.getWorkBuilding();
                    if (work == null || citizen.getJob() == null) {
                        continue;
                    }
                    if (!ColonyFacade.isBuiltAndActive(work) && !ColonyFacade.isBuilderBuilding(work)) {
                        continue;
                    }
                    if (applyEffectsToCitizen(citizen, durationSec, amp, amp)) {
                        appliedList.add(new CitizenBoost(citizen.getId(), amp, amp, true, durationSec, reasonKey));
                    }
                }
            }

            int total = appliedList.size();
            ACTIVE_BOOSTS.put(key, List.copyOf(appliedList));
            LAST_STATUS.put(key, new BoostStatus(total, reasonKey, amp, true));
            if (total > 0) {
                NotificationInbox.push(colony, "boost:golden_age", Component.translatable(
                        "com.colonygovernor.msg.golden_age_boost", colony.getName(), total
                ));
            }
            return total;
        }

        // =========================================================================
        // PALIERS PROGRESSIFS (1..98) SELON LA MOYENNE (INT + KNO) / 2
        // =========================================================================
        boolean allowCouriers = avg >= 30;
        boolean allowFood = avg >= 90;
        boolean needAction = boostBuilders || boostGuards || (allowCouriers && boostCouriers) || (allowFood && boostFood);
        if (!needAction) {
            LAST_STATUS.put(key, BoostStatus.NONE);
            ACTIVE_BOOSTS.put(key, List.of());
            return 0;
        }

        int durationSec;
        int speedAmp;
        int builderHasteAmp;
        int otherHasteAmp;

        if (avg >= 90) {
            durationSec = 55;
            speedAmp = 1;
            builderHasteAmp = 1;
            otherHasteAmp = 1;
        } else if (avg >= 60) {
            durationSec = 45;
            speedAmp = 1;
            builderHasteAmp = 0;
            otherHasteAmp = -1;
        } else if (avg >= 30) {
            durationSec = 35;
            speedAmp = 0;
            builderHasteAmp = 0;
            otherHasteAmp = -1;
        } else {
            durationSec = 25;
            speedAmp = 0;
            builderHasteAmp = -1;
            otherHasteAmp = -1;
        }

        String reasonKey;
        if (boostGuards) {
            reasonKey = "com.colonygovernor.boost.reason.attack";
        } else if (allowCouriers && boostCouriers && boostBuilders) {
            reasonKey = "com.colonygovernor.boost.reason.both";
        } else if (allowCouriers && boostCouriers) {
            reasonKey = "com.colonygovernor.boost.reason.couriers";
        } else if (boostBuilders) {
            reasonKey = "com.colonygovernor.boost.reason.builders";
        } else {
            reasonKey = "com.colonygovernor.boost.reason.food";
        }

        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!ColonyFacade.isBuiltAndActive(b) || b.getAllAssignedCitizen().isEmpty()) {
                continue;
            }
            if (boostBuilders && ColonyFacade.isBuilderBuilding(b)) {
                applyEffectsToBuilding(b, governorId, durationSec, speedAmp, builderHasteAmp, reasonKey, appliedList);
            } else if (allowCouriers && boostCouriers && (ColonyFacade.isCourierBuilding(b) || ColonyFacade.isWarehouseBuilding(b))) {
                applyEffectsToBuilding(b, governorId, durationSec, speedAmp, otherHasteAmp, reasonKey, appliedList);
            } else if (boostGuards && ColonyFacade.isGuardBuilding(b)) {
                applyEffectsToBuilding(b, governorId, durationSec, speedAmp, otherHasteAmp, reasonKey, appliedList);
            } else if (allowFood && boostFood && isFoodProducerBuilding(b)) {
                applyEffectsToBuilding(b, governorId, durationSec, speedAmp, otherHasteAmp, reasonKey, appliedList);
            }
        }

        int total = appliedList.size();
        ACTIVE_BOOSTS.put(key, List.copyOf(appliedList));
        LAST_STATUS.put(key, new BoostStatus(total, reasonKey, speedAmp, false));
        if (total > 0) {
            NotificationInbox.push(colony, "boost:" + reasonKey, Component.translatable(
                    "com.colonygovernor.msg.overload_boost",
                    colony.getName(), total, speedAmp + 1, Component.translatable(reasonKey)
            ));
        }
        return total;
    }

    private static void applyEffectsToBuilding(
            IBuilding b,
            int governorId,
            int durationSec,
            int speedAmp,
            int hasteAmp,
            String reasonKey,
            List<CitizenBoost> out
    ) {
        for (ICitizenData citizen : b.getAllAssignedCitizen()) {
            if (citizen != null && citizen.getId() != governorId
                    && applyEffectsToCitizen(citizen, durationSec, speedAmp, hasteAmp)) {
                out.add(new CitizenBoost(citizen.getId(), speedAmp, hasteAmp, false, durationSec, reasonKey));
            }
        }
    }

    /** Applique l'effet du Gouverneur + Vitesse/Hate avec visible=false (zéro particule) et showIcon=true. */
    private static boolean applyEffectsToCitizen(ICitizenData citizen, int durationSec, int speedAmp, int hasteAmp) {
        var opt = citizen.getEntity();
        if (opt.isEmpty()) {
            return false;
        }
        var entity = opt.get();
        int ticks = Math.max(40, durationSec * 20);
        int boonAmp = Math.max(0, Math.min(2, Math.max(speedAmp, hasteAmp)));
        if (ModGovernorEffects.GOVERNOR_BOON.isPresent()) {
            entity.addEffect(new MobEffectInstance(
                    ModGovernorEffects.GOVERNOR_BOON.get(), ticks, boonAmp, true, false, true));
        }
        if (speedAmp >= 0) {
            entity.addEffect(new MobEffectInstance(
                    MobEffects.MOVEMENT_SPEED, ticks, Math.min(2, speedAmp), true, false, true));
        }
        if (hasteAmp >= 0) {
            entity.addEffect(new MobEffectInstance(
                    MobEffects.DIG_SPEED, ticks, Math.min(2, hasteAmp), true, false, true));
        }
        return true;
    }

    private static boolean isFoodProducerBuilding(IBuilding b) {
        String s = b.getSchematicName() != null ? b.getSchematicName().toLowerCase(Locale.ROOT) : "";
        String cls = b.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        return s.contains("farm") || s.contains("cook") || s.contains("baker") || s.contains("fisher")
                || cls.contains("farmer") || cls.contains("cook") || cls.contains("baker");
    }
}
