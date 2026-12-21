package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.jobs.IJob;
import com.minecolonies.api.colony.requestsystem.manager.IRequestManager;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.resolver.IRequestResolver;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.entity.citizen.citizenhandlers.ICitizenHappinessHandler;
import com.minecolonies.api.entity.citizen.happiness.IHappinessModifier;
import com.minecolonies.api.util.constant.HappinessConstants;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.plan.ColonyPlanEvaluator;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Diagnostics en lecture seule (v1.0.2) :
 * - Detection fiable par classe reelle MineColonies (BuildingBuilder, Deliveryman/Courier, IWareHouse, Guard).
 * - Distingue Couriers "Aucun (0)" de "OK", et Batisseur "En construction (N0)" de "Aucun Batisseur actif".
 * - Journalise un audit compact (une seule fois par changement) pour Couriers et Batisseurs.
 */
public final class ColonyDiagnostics {

    private static final Map<String, String> LAST_COURIER_LOG = new ConcurrentHashMap<>();
    private static final Map<String, String> LAST_BUILDER_LOG = new ConcurrentHashMap<>();

    public record CourierReport(
            int builtCouriers,
            int staffedCouriers,
            int totalBuildings,
            int blockedCount,
            int warehouseItems,
            String statusKey
    ) {
        public boolean isOverloaded() {
            return "com.colonygovernor.gui.diag.courier_overloaded".equals(statusKey);
        }
    }

    public record BuilderReport(
            int builtBuilders,
            int staffedBuilders,
            int freeBuilders,
            int activeWorkOrders,
            int maxBuilderLevel,
            int requiredPlanLevel,
            String statusKey
    ) {
        public boolean isLevelCapped() {
            return "com.colonygovernor.gui.diag.builder_level_cap".equals(statusKey);
        }
    }

    public record HappinessComplaints(
            int securityComplaints,
            int unprotectedBuildings,
            int housingComplaints,
            int healthComplaints,
            int foodComplaints
    ) {
        public boolean needsGuardTower() {
            return securityComplaints > 0 || unprotectedBuildings >= 2;
        }
    }

    public record VitalsReport(
            int citizens,
            int injuredCount,
            int guardCount,
            int recommendedGuards,
            int foodStock,
            double happiness,
            boolean underAttack,
            boolean hasRestaurant,
            boolean hasHospital,
            String statusKey
    ) {
    }

    public record LocatedBlocker(
            BlockPos buildingPos,
            Component buildingName,
            Component itemDescription
    ) {
    }

    private ColonyDiagnostics() {
    }

    public static void resetLogs() {
        LAST_COURIER_LOG.clear();
        LAST_BUILDER_LOG.clear();
    }

    public static HappinessComplaints inspectComplaints(IColony colony) {
        int sec = 0;
        int home = 0;
        int health = 0;
        int food = 0;

        for (ICitizenData c : colony.getCitizenManager().getCitizens()) {
            if (c == null) continue;
            ICitizenHappinessHandler hh = c.getCitizenHappinessHandler();
            if (hh == null) continue;
            if (isUnhappy(hh, HappinessConstants.SECURITY, c)) sec++;
            if (isUnhappy(hh, HappinessConstants.HOMELESSNESS, c)) home++;
            if (isUnhappy(hh, HappinessConstants.HEALTH, c)) health++;
            if (isUnhappy(hh, HappinessConstants.FOOD, c)) food++;
        }

        int unprotected = 0;
        int builtTotal = 0;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!ColonyFacade.isBuiltAndActive(b)) continue;
            builtTotal++;
            if (!ColonyFacade.isGuardBuilding(b) && !b.isGuardBuildingNear()) {
                unprotected++;
            }
        }
        if (builtTotal < 3) {
            unprotected = 0;
        }

        return new HappinessComplaints(sec, unprotected, home, health, food);
    }

    private static boolean isUnhappy(ICitizenHappinessHandler hh, String modId, ICitizenData citizen) {
        IHappinessModifier mod = hh.getModifier(modId);
        return mod != null && mod.getFactor(citizen) < 0.95;
    }

    public static CourierReport inspectCouriers(IColony colony) {
        int builtCouriers = 0;
        int staffedCouriers = 0;
        int totalBuilt = 0;
        StringBuilder details = new StringBuilder();

        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!ColonyFacade.isBuiltAndActive(b)) continue;
            totalBuilt++;
            if (ColonyFacade.isCourierBuilding(b)) {
                builtCouriers++;
                int assigned = b.getAllAssignedCitizen().size();
                if (assigned > 0) {
                    staffedCouriers++;
                }
                details.append("[")
                        .append(b.getClass().getSimpleName())
                        .append(" disp=").append(b.getBuildingDisplayName())
                        .append(" sch=").append(b.getSchematicName())
                        .append(" L").append(b.getBuildingLevel())
                        .append(" staff=").append(assigned)
                        .append(" pos=").append(b.getPosition().toShortString())
                        .append("] ");
            }
        }

        ColonyFacade.WarehouseSummary wh = ColonyFacade.inspectWarehouses(colony);
        ColonyFacade.BlockerSummary blockers = ColonyFacade.inspectBlockers(colony, 20);
        String statusKey = "com.colonygovernor.gui.diag.ok";
        if (builtCouriers == 0 && wh.warehouseCount() == 0) {
            statusKey = "com.colonygovernor.gui.diag.courier_none";
        } else if (wh.warehouseCount() > 0 && staffedCouriers == 0) {
            statusKey = "com.colonygovernor.gui.diag.no_courier";
        } else if (wh.totalItems() >= 128 && blockers.totalBlocked() >= 2
                && staffedCouriers > 0
                && (totalBuilt > staffedCouriers * 6 || blockers.totalBlocked() >= staffedCouriers * 3)) {
            statusKey = "com.colonygovernor.gui.diag.courier_overloaded";
        }

        String sig = staffedCouriers + "/" + builtCouriers + "|wh=" + wh.warehouseCount() + "|status=" + statusKey + "|" + details;
        String colKey = ColonyFacade.keyOf(colony);
        if (!sig.equals(LAST_COURIER_LOG.put(colKey, sig))) {
            ColonyGovernorMod.LOGGER.info("[Colony Governor] Courier audit ({}): {}", colony.getName(), sig);
        }

        return new CourierReport(builtCouriers, staffedCouriers, totalBuilt, blockers.totalBlocked(), wh.totalItems(), statusKey);
    }

    public static BuilderReport inspectBuilders(IColony colony) {
        int builtBuilders = 0;
        int unbuiltBuilders = 0;
        int staffedBuilders = 0;
        StringBuilder details = new StringBuilder();

        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null || !ColonyFacade.isBuilderBuilding(b)) continue;
            int assigned = b.getAllAssignedCitizen().size();
            if (ColonyFacade.isBuiltAndActive(b)) {
                builtBuilders++;
                if (assigned > 0) {
                    staffedBuilders++;
                }
            } else {
                unbuiltBuilders++;
            }
            details.append("[")
                    .append(b.getClass().getSimpleName())
                    .append(" disp=").append(b.getBuildingDisplayName())
                    .append(" sch=").append(b.getSchematicName())
                    .append(" L").append(b.getBuildingLevel())
                    .append(" built=").append(b.isBuilt())
                    .append(" staff=").append(assigned)
                    .append(" pos=").append(b.getPosition().toShortString())
                    .append("] ");
        }

        int freeBuilders = ColonyFacade.findFreeBuilders(colony).size();
        int activeWorkOrders = ColonyFacade.workOrders(colony).size();
        int maxBuilderLevel = ColonyFacade.highestBuilderLevel(colony);

        int requiredLevel = 1;
        ColonyPlanEvaluator.PlanProgress progress = ColonyPlanEvaluator.evaluate(colony);
        if (!progress.isComplete()) {
            for (ColonyPlanEvaluator.GoalProgress gp : progress.currentStageGoals()) {
                if (gp.state() != ColonyPlanEvaluator.GoalState.DONE) {
                    requiredLevel = Math.max(requiredLevel, gp.goal().minLevel());
                }
            }
        }

        String statusKey = "com.colonygovernor.gui.diag.ok";
        if (builtBuilders == 0 && unbuiltBuilders > 0) {
            statusKey = "com.colonygovernor.gui.diag.builder_building";
        } else if (staffedBuilders == 0) {
            statusKey = "com.colonygovernor.gui.diag.no_builder";
        } else if (requiredLevel > maxBuilderLevel) {
            statusKey = "com.colonygovernor.gui.diag.builder_level_cap";
        } else if (activeWorkOrders >= Math.max(2, staffedBuilders * 2) && freeBuilders == 0) {
            statusKey = "com.colonygovernor.gui.diag.builder_overloaded";
        }

        String sig = staffedBuilders + "/" + builtBuilders + "(unbuilt=" + unbuiltBuilders + ",maxL=" + maxBuilderLevel + ")|status=" + statusKey + "|" + details;
        String colKey = ColonyFacade.keyOf(colony);
        if (!sig.equals(LAST_BUILDER_LOG.put(colKey, sig))) {
            ColonyGovernorMod.LOGGER.info("[Colony Governor] Builder audit ({}): {}", colony.getName(), sig);
        }

        return new BuilderReport(builtBuilders, staffedBuilders, freeBuilders, activeWorkOrders, maxBuilderLevel, requiredLevel, statusKey);
    }

    public static VitalsReport inspectVitals(IColony colony) {
        int citizens = colony.getCitizenManager().getCurrentCitizenCount();
        int injured = 0;
        int guards = 0;

        for (ICitizenData c : colony.getCitizenManager().getCitizens()) {
            if (c == null) continue;
            IJob<?> job = c.getJob();
            if (job != null && job.isGuard()) {
                guards++;
            }
            boolean isInjured = c.getEntity()
                    .map(e -> e.getMaxHealth() > 0 && e.getHealth() < e.getMaxHealth() * 0.75f)
                    .orElse(false);
            if (isInjured) {
                injured++;
            }
        }

        boolean hasRestaurant = false;
        boolean hasHospital = false;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!ColonyFacade.isBuiltAndActive(b)) continue;
            String cls = b.getClass().getSimpleName().toLowerCase(Locale.ROOT);
            String disp = b.getBuildingDisplayName() != null ? b.getBuildingDisplayName().toLowerCase(Locale.ROOT) : "";
            if (cls.contains("cook") || cls.contains("restaurant") || disp.contains("cook") || disp.contains("restaurant")) {
                hasRestaurant = true;
            }
            if (cls.contains("hospital") || disp.contains("hospital")) {
                hasHospital = true;
            }
        }

        StockTracker.Snapshot stock = StockTracker.sample(colony);
        int food = stock.count(StockTracker.Category.FOOD);
        int recommendedGuards = citizens >= 5 ? Math.max(1, citizens / 5) : 0;
        boolean underAttack = colony.isColonyUnderAttack();
        double happiness = colony.getOverallHappiness();

        String statusKey = "com.colonygovernor.gui.vitals.ok";
        if (underAttack) {
            statusKey = "com.colonygovernor.gui.vitals.attack";
        } else if (injured > 0) {
            statusKey = "com.colonygovernor.gui.vitals.injured";
        } else if (citizens >= 6 && food < citizens * 4) {
            statusKey = "com.colonygovernor.gui.vitals.low_food";
        } else if (recommendedGuards > 0 && guards < recommendedGuards) {
            statusKey = "com.colonygovernor.gui.vitals.low_guards";
        }

        return new VitalsReport(citizens, injured, guards, recommendedGuards, food, happiness, underAttack, hasRestaurant, hasHospital, statusKey);
    }

    public static void emitAlerts(IColony colony) {
        VitalsReport vitals = inspectVitals(colony);
        if (vitals.underAttack()) {
            NotificationInbox.push(colony, "alert:under_attack",
                    Component.translatable("com.colonygovernor.alert.under_attack", colony.getName()));
        }
        if (vitals.injuredCount() > 0) {
            NotificationInbox.push(colony, "alert:injured",
                    Component.translatable("com.colonygovernor.alert.injured", colony.getName(), vitals.injuredCount()));
        }
        if (vitals.citizens() >= 6 && vitals.foodStock() < vitals.citizens() * 4) {
            NotificationInbox.push(colony, "alert:low_food",
                    Component.translatable("com.colonygovernor.alert.low_food", colony.getName(), vitals.foodStock()));
        }
        if (vitals.recommendedGuards() > 0 && vitals.guardCount() < vitals.recommendedGuards()) {
            NotificationInbox.push(colony, "alert:low_guards",
                    Component.translatable("com.colonygovernor.alert.low_guards",
                            colony.getName(), vitals.guardCount(), vitals.citizens(), vitals.recommendedGuards()));
        }

        CourierReport couriers = inspectCouriers(colony);
        if (couriers.isOverloaded()) {
            NotificationInbox.push(colony, "alert:courier_overload",
                    Component.translatable("com.colonygovernor.alert.courier_overload", colony.getName(), couriers.blockedCount()));
        }

        BuilderReport builders = inspectBuilders(colony);
        if (builders.isLevelCapped()) {
            NotificationInbox.push(colony, "alert:builder_cap:" + builders.requiredPlanLevel(),
                    Component.translatable("com.colonygovernor.alert.builder_cap",
                            colony.getName(), builders.requiredPlanLevel(), builders.maxBuilderLevel()));
        }
    }

    public static List<LocatedBlocker> inspectLocatedBlockers(IColony colony, int maxSamples) {
        List<LocatedBlocker> out = new ArrayList<>();
        IRequestManager rm = colony.getRequestManager();
        if (rm == null) {
            return out;
        }
        IRequestResolver<?> playerResolver = rm.getPlayerResolver();
        IRequestResolver<?> retryingResolver = rm.getRetryingRequestResolver();

        for (IBuilding building : colony.getServerBuildingManager().getBuildings().values()) {
            if (building == null) continue;
            var openMap = building.getOpenRequestsByRequestableType();
            if (openMap == null || openMap.isEmpty()) continue;
            for (Collection<IToken<?>> tokens : openMap.values()) {
                if (tokens == null) continue;
                for (IToken<?> token : tokens) {
                    IRequest<?> req = rm.getRequestForToken(token);
                    if (req == null) continue;
                    IRequestResolver<?> resolver = rm.getResolverForRequest(token);
                    if (resolver == null || resolver.equals(playerResolver) || resolver.equals(retryingResolver)) {
                        out.add(new LocatedBlocker(
                                building.getPosition(),
                                ColonyFacade.buildingDisplayName(building),
                                req.getShortDisplayString()
                        ));
                        if (out.size() >= maxSamples) {
                            return out;
                        }
                    }
                }
            }
        }
        return out;
    }
}
