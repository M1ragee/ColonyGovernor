package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.GovernorSavedData;
import com.mirage.colonygovernor.core.GovernorDoctrine.Pillar;
import com.mirage.colonygovernor.core.GovernorDoctrine.Preset;
import com.mirage.colonygovernor.plan.ColonyPlanEvaluator;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Politique Architecte v1.1 (Socle vital + Doctrines + Demographie naturelle + Quartiers + Securite calculee) :
 * 1. Socle vital immuable (tous presets) : Cabane de Batisseur N1 -> Bucheron -> Mine.
 * 2. Demographie naturelle : manque de lits/population -> Residences (naissances) -> Enfants -> Ecole -> Bibliotheque.
 *    La Taverne n'est jamais imposee au depart (uniquement optionnelle en milieu de partie).
 * 3. Securite calculee : Tours de Garde dans les quartiers non couverts, puis Quartier Militaire (Caserne, Archerie, Combat Academy).
 * 4. Nourriture intelligente : Pecheur uniquement si plan d'eau suffisant, sinon Ferme.
 * 5. Priorites ponderees par la Personnalite (GovernorDoctrine) + filtre strict Universite.
 */
public final class ArchitectPolicy implements GovernorPolicy {

    public static final String POLICY_PLACE = "architect_place";
    public static final String POLICY_BUILDER = "architect_builder";
    public static final String POLICY_LOGISTICS = "architect_logistics";

    private static final Map<String, Boolean> AUTO_PLACE_ENABLED = new ConcurrentHashMap<>();

    private record PlacementNeed(String buildingKey, Component triggerReason, int priority) {
    }

    private static boolean defaultAutoPlace() {
        return !GovernorConfig.SERVER_SPEC.isLoaded() || GovernorConfig.SERVER.autoPlaceBuildings.get();
    }

    public static boolean isAutoPlaceEnabled(IColony colony) {
        return AUTO_PLACE_ENABLED.getOrDefault(ColonyFacade.keyOf(colony), defaultAutoPlace());
    }

    public static void setAutoPlaceEnabled(IColony colony, boolean enabled) {
        AUTO_PLACE_ENABLED.put(ColonyFacade.keyOf(colony), enabled);
    }

    public static boolean toggleAutoPlace(IColony colony) {
        String key = ColonyFacade.keyOf(colony);
        boolean next = !isAutoPlaceEnabled(colony);
        AUTO_PLACE_ENABLED.put(key, next);
        GovernorSavedData.saveColonySettings(colony);
        return next;
    }

    public static void resetAll() {
        AUTO_PLACE_ENABLED.clear();
    }

    @Override
    public String id() {
        return "architect";
    }

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        if (RaidCrisisManager.isUnderRaid(colony)) {
            return List.of();
        }
        List<GovernorAction> actions = new ArrayList<>();
        ColonyPlanEvaluator.PlanProgress progress = ColonyPlanEvaluator.evaluate(colony);
        int maxBuilderLevel = ColonyFacade.highestBuilderLevel(colony);

        // 1. Escalade niveau Builder (L1 -> L5)
        if (!progress.isComplete() && maxBuilderLevel > 0) {
            for (ColonyPlanEvaluator.GoalProgress gp : progress.currentStageGoals()) {
                if (gp.state() != ColonyPlanEvaluator.GoalState.DONE && gp.goal().minLevel() > maxBuilderLevel) {
                    IBuilding builderToUpgrade = findUpgradeableBuilder(colony, gp.goal().minLevel());
                    if (builderToUpgrade != null) {
                        BlockPos bPos = builderToUpgrade.getPosition();
                        int curLvl = builderToUpgrade.getBuildingLevel();
                        int nextLvl = curLvl + 1;
                        String goalLabel = gp.goal().label();
                        int reqLvl = gp.goal().minLevel();

                        actions.add(new GovernorAction(
                                POLICY_BUILDER,
                                "upgrade_builder:" + bPos.asLong() + ":" + nextLvl,
                                Component.translatable("com.colonygovernor.policy.architect_builder_summary", curLvl, nextLvl, goalLabel),
                                Component.translatable("com.colonygovernor.policy.architect_builder_title", curLvl, nextLvl),
                                Component.translatable("com.colonygovernor.policy.architect_builder_target", goalLabel, reqLvl),
                                Component.translatable("com.colonygovernor.policy.architect_builder_why"),
                                95,
                                c -> ColonyFacade.requestBuildingUpgrade(c, bPos)
                        ));
                        break;
                    }
                }
            }
        }

        // 2. Reaction Couriers surcharges : upgrade Entrepot si capacite Couriers atteinte
        ColonyDiagnostics.CourierReport courierDiag = ColonyDiagnostics.inspectCouriers(colony);
        int warehouseCourierCap = warehouseCourierCapacity(colony);
        if (maxBuilderLevel > 0 && courierDiag.isOverloaded()
                && courierDiag.builtCouriers() >= warehouseCourierCap && warehouseCourierCap > 0) {
            IBuilding whToUpgrade = findUpgradeableWarehouse(colony, maxBuilderLevel);
            if (whToUpgrade != null) {
                BlockPos wPos = whToUpgrade.getPosition();
                int curLvl = whToUpgrade.getBuildingLevel();
                int nextLvl = curLvl + 1;
                actions.add(new GovernorAction(
                        POLICY_LOGISTICS,
                        "upgrade_warehouse:" + wPos.asLong() + ":" + nextLvl,
                        Component.translatable("com.colonygovernor.policy.architect_warehouse_summary", curLvl, nextLvl),
                        Component.translatable("com.colonygovernor.policy.architect_warehouse_title", curLvl, nextLvl),
                        Component.translatable("com.colonygovernor.policy.architect_warehouse_target",
                                courierDiag.builtCouriers(), warehouseCourierCap),
                        Component.translatable("com.colonygovernor.policy.architect_warehouse_why"),
                        89 + GovernorDoctrine.priorityBonus(colony, Pillar.LOGISTICS),
                        c -> ColonyFacade.requestBuildingUpgrade(c, wPos)
                ));
            } else {
                IBuilding courierToUpgrade = findUpgradeableCourier(colony, maxBuilderLevel);
                if (courierToUpgrade != null) {
                    BlockPos cPos = courierToUpgrade.getPosition();
                    int curLvl = courierToUpgrade.getBuildingLevel();
                    int nextLvl = curLvl + 1;
                    Component cName = ColonyFacade.buildingDisplayName(courierToUpgrade);
                    actions.add(new GovernorAction(
                            POLICY_LOGISTICS,
                            "upgrade_courier:" + cPos.asLong() + ":" + nextLvl,
                            Component.translatable("com.colonygovernor.policy.architect_courier_upgrade_summary", cName, curLvl, nextLvl),
                            Component.translatable("com.colonygovernor.policy.architect_courier_upgrade_title", cName, curLvl, nextLvl),
                            Component.translatable("com.colonygovernor.policy.architect_courier_upgrade_target"),
                            Component.translatable("com.colonygovernor.policy.architect_courier_upgrade_why"),
                            84 + GovernorDoctrine.priorityBonus(colony, Pillar.LOGISTICS),
                            c -> ColonyFacade.requestBuildingUpgrade(c, cPos)
                    ));
                }
            }
        }

        // 2b. Politique d'upgrades intelligente (v1.4) : densifier Maisons (N1->N3), Production, Defense, Universite
        if (maxBuilderLevel >= 2 && ColonyFacade.workOrders(colony).size() < 2) {
            GovernorAction smartUpgrade = evaluateSmartUpgrade(colony, maxBuilderLevel);
            if (smartUpgrade != null) {
                actions.add(smartUpgrade);
            }
        }

        // 3. Collecte dynamique des besoins de nouveaux batiments
        Level rawWorld = colony.getWorld();
        if (!(rawWorld instanceof ServerLevel level)) {
            return actions;
        }
        GovernorTools.ToolSet tools = GovernorTools.inspect(colony);
        List<PlacementNeed> needs = collectDynamicNeeds(colony, level, progress, tools, courierDiag, warehouseCourierCap, maxBuilderLevel);
        needs.sort(Comparator.comparingInt(PlacementNeed::priority).reversed());

        for (PlacementNeed need : needs) {
            Optional<BlueprintArchitect.ResolvedBlueprint> optBp = BlueprintArchitect.resolveBlueprint(colony, need.buildingKey());
            if (optBp.isEmpty()) {
                continue;
            }
            BlueprintArchitect.ResolvedBlueprint resolved = optBp.get();

            if (!BlueprintArchitect.isUnlockedByResearch(colony, resolved.hutBlock())) {
                continue;
            }

            if (GovernorTools.countItem(colony, resolved.hutBlock().asItem()) < 1) {
                GovernorQuestManager.ensureRequisition(
                        colony,
                        "hut:" + resolved.spec().canonicalKey(),
                        resolved.hutBlock().asItem(),
                        1,
                        Component.translatable("com.colonygovernor.quest.reason.hut_needed",
                                resolved.realBlockName(), need.triggerReason())
                );
                continue;
            }

            BlueprintArchitect.PlacementCandidate candidate = BlueprintArchitect.findPlacementCandidate(colony, level, resolved, tools);
            if (candidate == null) {
                continue;
            }
            BlockPos spot = candidate.anchor();
            String targetKey = candidate.requiresClaim()
                    ? "com.colonygovernor.policy.architect_place_target_claim"
                    : "com.colonygovernor.policy.architect_place_target";
            String whyKey = candidate.requiresClaim()
                    ? "com.colonygovernor.policy.architect_place_why_claim"
                    : "com.colonygovernor.policy.architect_place_why";

            actions.add(new GovernorAction(
                    POLICY_PLACE,
                    "place:" + resolved.spec().canonicalKey(),
                    Component.translatable("com.colonygovernor.policy.architect_place_summary",
                            resolved.realBlockName(), resolved.blueprintName(), spot.getX(), spot.getY(), spot.getZ()),
                    Component.translatable("com.colonygovernor.policy.architect_place_title",
                            resolved.realBlockName(), resolved.blueprintName(), spot.getX(), spot.getY(), spot.getZ()),
                    Component.translatable(targetKey,
                            need.triggerReason(), resolved.sizeX(), resolved.sizeY(), resolved.sizeZ()),
                    Component.translatable(whyKey),
                    need.priority(),
                    c -> BlueprintArchitect.placeBlueprintHut(c, resolved, candidate)
            ));
            break;
        }

        return actions;
    }

    private static List<PlacementNeed> collectDynamicNeeds(
            IColony colony,
            ServerLevel level,
            ColonyPlanEvaluator.PlanProgress progress,
            GovernorTools.ToolSet tools,
            ColonyDiagnostics.CourierReport courierDiag,
            int warehouseCourierCap,
            int maxBuilderLevel
    ) {
        Map<String, PlacementNeed> byKey = new LinkedHashMap<>();
        Component firstLockedBuildingName = null;

        // =========================================================================
        // 0. SOCLE VITAL IMMUABLE (tous presets) : Batisseur N1 -> Bucheron -> Mine
        // =========================================================================
        if (maxBuilderLevel <= 0) {
            if (!hasUnbuiltBuildingKey(colony, "builder")) {
                addOrNoteLocked(colony, byKey, "builder",
                        Component.translatable("com.colonygovernor.trigger.first_builder"), 100, null);
            }
            return new ArrayList<>(byKey.values());
        }

        boolean hasForester = ColonyFacade.countBuiltByKey(colony, "lumberjack", "forester") > 0;
        boolean hasMiner = ColonyFacade.countBuiltByKey(colony, "miner") > 0;
        if (!hasForester && !hasUnbuiltBuildingKey(colony, "lumberjack", "forester")) {
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "lumberjack",
                    Component.translatable("com.colonygovernor.trigger.starter_core"), 98, firstLockedBuildingName);
        }
        if (!hasMiner && !hasUnbuiltBuildingKey(colony, "miner")) {
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "miner",
                    Component.translatable("com.colonygovernor.trigger.starter_core"), 96, firstLockedBuildingName);
        }
        // Tant que le socle Bucheron + Mine n'est pas en place ou en cours, on ne disperse pas les chantiers
        if ((!hasForester && !hasUnbuiltBuildingKey(colony, "lumberjack", "forester"))
                || (!hasMiner && !hasUnbuiltBuildingKey(colony, "miner"))) {
            return new ArrayList<>(byKey.values());
        }

        int pRes = GovernorDoctrine.priorityBonus(colony, Pillar.RESOURCES);
        int pLog = GovernorDoctrine.priorityBonus(colony, Pillar.LOGISTICS);
        int pPop = GovernorDoctrine.priorityBonus(colony, Pillar.POPULATION);
        int pDef = GovernorDoctrine.priorityBonus(colony, Pillar.DEFENSE);
        int pSci = GovernorDoctrine.priorityBonus(colony, Pillar.RESEARCH);

        ColonyDiagnostics.HappinessComplaints complaints = ColonyDiagnostics.inspectComplaints(colony);
        ColonyDiagnostics.VitalsReport vitals = ColonyDiagnostics.inspectVitals(colony);
        ColonyFacade.HousingSummary housing = ColonyFacade.housingStats(colony);
        int children = ColonyFacade.countChildren(colony);

        // =========================================================================
        // A. DEMOGRAPHIE NATURELLE : Residences -> Enfants -> Ecole -> Bibliotheque
        // =========================================================================
        boolean needBeds = complaints.housingComplaints() > 0
                || (housing.totalBeds() == 0)
                || (housing.totalBeds() > 0 && housing.usedBeds() >= housing.totalBeds() - 1);
        boolean canDensifyExistingHouse = maxBuilderLevel >= 2
                && ColonyFacade.countBuiltByKey(colony, "citizen", "residence", "house") >= 1
                && (findUpgradeableHouse(colony, maxBuilderLevel) != null
                || hasActiveWorkOrderOnKey(colony, "citizen", "residence", "house"));
        if (needBeds && !canDensifyExistingHouse && !hasUnbuiltBuildingKey(colony, "citizen", "residence", "house")) {
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "citizen",
                    Component.translatable("com.colonygovernor.trigger.housing"), 82 + pPop, firstLockedBuildingName);
        }

        // Ecole des qu'il y a des enfants dans la colonie
        if (children > 0
                && ColonyFacade.countBuiltByKey(colony, "school") == 0
                && !hasUnbuiltBuildingKey(colony, "school")) {
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "school",
                    Component.translatable("com.colonygovernor.trigger.children_school", children), 79 + pPop + pSci / 2, firstLockedBuildingName);
        }

        // Bibliotheque en milieu de partie (citoyens >= 14 + Ecole ou Universite)
        if (vitals.citizens() >= 14
                && (ColonyFacade.countBuiltByKey(colony, "school") > 0 || ColonyFacade.countBuiltByKey(colony, "university") > 0)
                && ColonyFacade.countBuiltByKey(colony, "library") == 0
                && !hasUnbuiltBuildingKey(colony, "library")) {
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "library",
                    Component.translatable("com.colonygovernor.trigger.education"), 70 + pSci, firstLockedBuildingName);
        }

        // Taverne : JAMAIS imposee au debut, uniquement optionnelle en milieu de partie sous Maire ou bonheur bas
        if (vitals.citizens() >= 10
                && ColonyFacade.countBuiltByKey(colony, "citizen", "residence", "house") >= 2
                && ColonyFacade.countBuiltByKey(colony, "tavern") == 0
                && !hasUnbuiltBuildingKey(colony, "tavern")
                && (GovernorDoctrine.getPreset(colony) == Preset.MAYOR || vitals.happiness() < 6.5)) {
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "tavern",
                    Component.translatable("com.colonygovernor.trigger.tavern_optional"), 64 + pPop, firstLockedBuildingName);
        }

        // =========================================================================
        // B. SECURITE PAR QUARTIER -> QUARTIER MILITAIRE (Caserne, Archerie, Combat)
        // =========================================================================
        int targetGuards = vitals.citizens() >= 5
                ? Math.max(1, (int) Math.ceil(vitals.citizens() * 0.25 * GovernorDoctrine.guardMultiplier(colony)))
                : 0;
        int builtTowers = ColonyFacade.countBuiltByKey(colony, "guardtower");
        int builtBarracks = ColonyFacade.countBuiltByKey(colony, "barracks");

        boolean needMilitaryDistrict = (vitals.citizens() >= 16 || (builtTowers >= 3 && vitals.guardCount() < targetGuards))
                && builtBarracks == 0 && !hasUnbuiltBuildingKey(colony, "barracks");

        if (needMilitaryDistrict) {
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "barracks",
                    Component.translatable("com.colonygovernor.trigger.military_district"), 85 + pDef, firstLockedBuildingName);
        } else if ((complaints.needsGuardTower() || (targetGuards > 0 && vitals.guardCount() < targetGuards))
                && !hasUnbuiltBuildingKey(colony, "guard")) {
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "guardtower",
                    Component.translatable("com.colonygovernor.trigger.security"), 81 + pDef, firstLockedBuildingName);
        }

        // Entrainement militaire une fois la Caserne construite
        if (builtBarracks > 0) {
            if (ColonyFacade.countBuiltByKey(colony, "archery") == 0 && !hasUnbuiltBuildingKey(colony, "archery")) {
                firstLockedBuildingName = addOrNoteLocked(colony, byKey, "archery",
                        Component.translatable("com.colonygovernor.trigger.military_training"), 68 + pDef, firstLockedBuildingName);
            }
            if (ColonyFacade.countBuiltByKey(colony, "combatacademy") == 0 && !hasUnbuiltBuildingKey(colony, "combat")) {
                firstLockedBuildingName = addOrNoteLocked(colony, byKey, "combatacademy",
                        Component.translatable("com.colonygovernor.trigger.military_training"), 67 + pDef, firstLockedBuildingName);
            }
        }

        // =========================================================================
        // C. SANTE & NOURRITURE (Pecheur seulement si eau, sinon Ferme + Restaurant)
        // =========================================================================
        if (complaints.healthComplaints() > 0 && !vitals.hasHospital() && !hasUnbuiltBuildingKey(colony, "hospital")) {
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "hospital",
                    Component.translatable("com.colonygovernor.trigger.health"), 84 + pPop, firstLockedBuildingName);
        }
        boolean hasFoodProducer = ColonyFacade.countBuiltByKey(colony, "farmer", "farm", "fisherman", "fisher") > 0;
        if (!hasFoodProducer && vitals.citizens() >= 5 && !hasUnbuiltBuildingKey(colony, "farm", "fisher")) {
            // Prefere Ferme ; Pecheur seulement si la colonie possede un vrai lac/riviere
            String foodKey = ColonyDistricts.colonyHasFishingWater(colony, level) && vitals.foodStock() < 32
                    ? "farmer"
                    : "farmer";
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, foodKey,
                    Component.translatable("com.colonygovernor.trigger.food"), 83 + pRes, firstLockedBuildingName);
        } else if (vitals.citizens() >= 8 && ColonyFacade.countBuiltByKey(colony, "fisherman", "fisher") == 0
                && !hasUnbuiltBuildingKey(colony, "fisher")
                && ColonyDistricts.colonyHasFishingWater(colony, level)
                && vitals.foodStock() < vitals.citizens() * 6) {
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "fisherman",
                    Component.translatable("com.colonygovernor.trigger.fishing_water"), 73 + pRes, firstLockedBuildingName);
        }
        if ((complaints.foodComplaints() > 0 || vitals.citizens() >= 8)
                && !vitals.hasRestaurant() && !hasUnbuiltBuildingKey(colony, "cook", "restaurant", "dining")) {
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "cook",
                    Component.translatable("com.colonygovernor.trigger.food"), 80 + pPop, firstLockedBuildingName);
        }

        // =========================================================================
        // D. LOGISTIQUE : Entrepot puis 1er Courier juste apres le socle, puis extension
        // =========================================================================
        boolean hasWarehouseBuilt = ColonyFacade.countBuiltByKey(colony, "warehouse") > 0;
        boolean hasWarehouseUnbuilt = hasUnbuiltBuildingKey(colony, "warehouse");
        if (!hasWarehouseBuilt && !hasWarehouseUnbuilt) {
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "warehouse",
                    Component.translatable("com.colonygovernor.trigger.post_starter_warehouse"),
                    90 + pLog, firstLockedBuildingName);
        }

        boolean needFirstCourier = (hasWarehouseBuilt || hasWarehouseUnbuilt)
                && courierDiag.builtCouriers() == 0;
        boolean overloadedWithRoom = courierDiag.isOverloaded()
                && courierDiag.staffedCouriers() >= courierDiag.builtCouriers()
                && courierDiag.builtCouriers() < warehouseCourierCap;
        if ((needFirstCourier || overloadedWithRoom) && !hasUnbuiltBuildingKey(colony, "deliveryman", "courier")) {
            Component trigger = Component.translatable(needFirstCourier
                    ? "com.colonygovernor.trigger.no_courier"
                    : "com.colonygovernor.trigger.courier_overload");
            int prio = needFirstCourier ? (88 + pLog) : (86 + pLog);
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "deliveryman", trigger, prio, firstLockedBuildingName);
        }

        ColonyDiagnostics.BuilderReport builderDiag = ColonyDiagnostics.inspectBuilders(colony);
        int maxRecommendedBuilders = Math.max(2, vitals.citizens() / 8);
        if ("com.colonygovernor.gui.diag.builder_overloaded".equals(builderDiag.statusKey())
                && builderDiag.builtBuilders() < maxRecommendedBuilders
                && builderDiag.staffedBuilders() >= builderDiag.builtBuilders()
                && !hasUnbuiltBuildingKey(colony, "builder")) {
            firstLockedBuildingName = addOrNoteLocked(colony, byKey, "builder",
                    Component.translatable("com.colonygovernor.trigger.builder_overload"), 82 + pLog, firstLockedBuildingName);
        }

        // =========================================================================
        // E. CHAINES D'ARTISANAT & PLAN ACTIF (filtre Universite)
        // =========================================================================
        for (ProductionChainAnalyzer.ChainRecommendation rec : ProductionChainAnalyzer.analyze(colony, tools)) {
            if (!hasUnbuiltBuildingKey(colony, rec.missingArtisanKey())) {
                firstLockedBuildingName = addOrNoteLocked(colony, byKey, rec.missingArtisanKey(),
                        Component.translatable("com.colonygovernor.trigger.chain", rec.requestedItemLabel()),
                        78 + pSci, firstLockedBuildingName);
            }
        }

        if (!progress.isComplete()) {
            for (ColonyPlanEvaluator.GoalProgress gp : progress.currentStageGoals()) {
                if (gp.state() == ColonyPlanEvaluator.GoalState.MISSING) {
                    firstLockedBuildingName = addOrNoteLocked(colony, byKey, gp.goal().building(),
                            Component.translatable("com.colonygovernor.trigger.plan", progress.currentStageName()),
                            75 + pRes / 2, firstLockedBuildingName);
                }
            }
        }

        // Universite : si un batiment utile est verrouille OU en mode Erudit des que Builder N2
        boolean scholarWantsUni = GovernorDoctrine.getPreset(colony) == Preset.SCHOLAR && maxBuilderLevel >= 2;
        if ((firstLockedBuildingName != null || scholarWantsUni)
                && !ProductionChainAnalyzer.hasBuildingKey(colony, "university")
                && !hasUnbuiltBuildingKey(colony, "university")) {
            Component reason = firstLockedBuildingName != null
                    ? Component.translatable("com.colonygovernor.trigger.research", firstLockedBuildingName)
                    : Component.translatable("com.colonygovernor.trigger.scholar_university");
            byKey.putIfAbsent("university", new PlacementNeed("university", reason, 77 + pSci));
        }

        return new ArrayList<>(byKey.values());
    }

    private static int warehouseCourierCapacity(IColony colony) {
        int cap = 0;
        List<IWareHouse> warehouses = colony.getServerBuildingManager().getWareHouses();
        if (warehouses != null) {
            for (IWareHouse wh : warehouses) {
                if (ColonyFacade.isBuiltAndActive(wh)) {
                    cap += wh.getBuildingLevel() * 2;
                }
            }
        }
        return cap;
    }

    private static IBuilding findUpgradeableWarehouse(IColony colony, int maxBuilderLevel) {
        List<IWareHouse> warehouses = colony.getServerBuildingManager().getWareHouses();
        if (warehouses == null) {
            return null;
        }
        IBuilding best = null;
        for (IWareHouse wh : warehouses) {
            if (!ColonyFacade.isBuiltAndActive(wh)) continue;
            int lvl = wh.getBuildingLevel();
            if (lvl < 5 && (lvl + 1) <= maxBuilderLevel && !ColonyFacade.hasWorkOrderFor(colony, wh.getPosition())) {
                if (best == null || lvl < best.getBuildingLevel()) {
                    best = wh;
                }
            }
        }
        return best;
    }

    private static IBuilding findUpgradeableCourier(IColony colony, int maxBuilderLevel) {
        IBuilding best = null;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!ColonyFacade.isBuiltAndActive(b) || !ColonyFacade.isCourierBuilding(b)) continue;
            int lvl = b.getBuildingLevel();
            if (lvl < 5 && (lvl + 1) <= maxBuilderLevel && !ColonyFacade.hasWorkOrderFor(colony, b.getPosition())) {
                if (best == null || lvl < best.getBuildingLevel()) {
                    best = b;
                }
            }
        }
        return best;
    }

    private static Component addOrNoteLocked(
            IColony colony,
            Map<String, PlacementNeed> byKey,
            String rawKey,
            Component reason,
            int priority,
            Component existingLocked
    ) {
        var spec = BlueprintArchitect.specForKey(rawKey);
        if (spec == null) {
            return existingLocked;
        }
        Block block = spec.resolveBlock();
        if (block == null) {
            return existingLocked;
        }
        if (!BlueprintArchitect.isUnlockedByResearch(colony, block)) {
            NotificationInbox.push(colony, "research_lock:" + spec.canonicalKey(), Component.translatable(
                    "com.colonygovernor.alert.research_locked", colony.getName(), block.getName()
            ));
            return existingLocked != null ? existingLocked : block.getName();
        }
        byKey.putIfAbsent(spec.canonicalKey(), new PlacementNeed(rawKey, reason, priority));
        return existingLocked;
    }

    private static boolean hasUnbuiltBuildingKey(IColony colony, String... keyParts) {
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null || ColonyFacade.isBuiltAndActive(b)) continue;
            String cls = b.getClass().getSimpleName().toLowerCase(Locale.ROOT);
            String disp = b.getBuildingDisplayName() != null ? b.getBuildingDisplayName().toLowerCase(Locale.ROOT) : "";
            String sch = b.getSchematicName() != null ? b.getSchematicName().toLowerCase(Locale.ROOT) : "";
            for (String keyPart : keyParts) {
                if (keyPart == null || keyPart.isBlank()) continue;
                String k = keyPart.toLowerCase(Locale.ROOT);
                if ("builder".equals(k) && ColonyFacade.isBuilderBuilding(b)) return true;
                if (("deliveryman".equals(k) || "courier".equals(k)) && ColonyFacade.isCourierBuilding(b)) return true;
                if (cls.contains(k) || disp.contains(k) || sch.contains(k)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static IBuilding findUpgradeableBuilder(IColony colony, int requiredLevel) {
        IBuilding best = null;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!ColonyFacade.isBuiltAndActive(b) || !ColonyFacade.isBuilderBuilding(b)) continue;
            if (b.getBuildingLevel() < requiredLevel && b.getBuildingLevel() < 5
                    && !ColonyFacade.hasWorkOrderFor(colony, b.getPosition())) {
                if (best == null || b.getBuildingLevel() > best.getBuildingLevel()) {
                    best = b;
                }
            }
        }
        return best;
    }

    private static GovernorAction evaluateSmartUpgrade(IColony colony, int maxBuilderLevel) {
        ColonyDiagnostics.HappinessComplaints complaints = ColonyDiagnostics.inspectComplaints(colony);
        ColonyDiagnostics.VitalsReport vitals = ColonyDiagnostics.inspectVitals(colony);
        ColonyFacade.HousingSummary housing = ColonyFacade.housingStats(colony);
        int pPop = GovernorDoctrine.priorityBonus(colony, Pillar.POPULATION);
        int pRes = GovernorDoctrine.priorityBonus(colony, Pillar.RESOURCES);
        int pDef = GovernorDoctrine.priorityBonus(colony, Pillar.DEFENSE);
        int pSci = GovernorDoctrine.priorityBonus(colony, Pillar.RESEARCH);

        // 1. Densification des Maisons (N1 -> N2 -> N3) des que les lits saturent
        boolean needBeds = complaints.housingComplaints() > 0
                || (housing.totalBeds() > 0 && housing.usedBeds() >= housing.totalBeds() - 1);
        if (needBeds && !hasActiveWorkOrderOnKey(colony, "citizen", "residence", "house")) {
            IBuilding house = findUpgradeableHouse(colony, maxBuilderLevel);
            if (house != null) {
                return buildSmartUpgradeAction(
                        house,
                        Component.translatable("com.colonygovernor.upgrade.reason.housing"),
                        85 + pPop
                );
            }
        }

        // 2. Nourriture tendue : monter Ferme ou Restaurant (N1 -> N3)
        boolean foodTight = complaints.foodComplaints() > 0
                || (vitals.citizens() >= 6 && vitals.foodStock() < vitals.citizens() * 5);
        if (foodTight) {
            IBuilding foodB = findLowestUpgradeableByKey(colony, Math.min(3, maxBuilderLevel), "farm", "farmer", "cook", "restaurant");
            if (foodB != null) {
                return buildSmartUpgradeAction(
                        foodB,
                        Component.translatable("com.colonygovernor.upgrade.reason.food"),
                        80 + pRes
                );
            }
        }

        // 3. Defense : monter une Tour de Garde ou Caserne si manque de gardes ou Capitaine
        int targetGuards = vitals.citizens() >= 5
                ? Math.max(1, (int) Math.ceil(vitals.citizens() * 0.25 * GovernorDoctrine.guardMultiplier(colony)))
                : 0;
        if ((vitals.guardCount() < targetGuards || GovernorDoctrine.getPreset(colony) == Preset.CAPTAIN)
                && vitals.citizens() >= 8) {
            IBuilding defB = findLowestUpgradeableByKey(colony, Math.min(3, maxBuilderLevel), "guardtower", "barracks");
            if (defB != null) {
                return buildSmartUpgradeAction(
                        defB,
                        Component.translatable("com.colonygovernor.upgrade.reason.defense"),
                        76 + pDef
                );
            }
        }

        // 4. Universite : debloquer plus de recherches paralleles et de paliers
        if (vitals.citizens() >= 10 || GovernorDoctrine.getPreset(colony) == Preset.SCHOLAR) {
            IBuilding uni = findLowestUpgradeableByKey(colony, Math.min(4, maxBuilderLevel), "university");
            if (uni != null) {
                return buildSmartUpgradeAction(
                        uni,
                        Component.translatable("com.colonygovernor.upgrade.reason.university"),
                        74 + pSci
                );
            }
        }

        // 5. Production de base (Bucheron, Mine) : monte N2 a 8+ citoyens, N3 a 16+ citoyens
        int prodCap = vitals.citizens() >= 16 ? Math.min(3, maxBuilderLevel)
                : (vitals.citizens() >= 8 ? Math.min(2, maxBuilderLevel) : 1);
        if (prodCap >= 2) {
            IBuilding prodB = findLowestUpgradeableByKey(colony, prodCap, "lumberjack", "forester", "miner");
            if (prodB != null) {
                return buildSmartUpgradeAction(
                        prodB,
                        Component.translatable("com.colonygovernor.upgrade.reason.production"),
                        72 + pRes
                );
            }
        }
        return null;
    }

    private static GovernorAction buildSmartUpgradeAction(IBuilding target, Component reason, int priority) {
        BlockPos pos = target.getPosition();
        int curLvl = target.getBuildingLevel();
        int nextLvl = curLvl + 1;
        Component name = ColonyFacade.buildingDisplayName(target);
        return new GovernorAction(
                POLICY_LOGISTICS,
                "smart_upgrade:" + pos.asLong() + ":" + nextLvl,
                Component.translatable("com.colonygovernor.policy.smart_upgrade_summary", name, curLvl, nextLvl, reason),
                Component.translatable("com.colonygovernor.policy.smart_upgrade_title", name, curLvl, nextLvl),
                Component.translatable("com.colonygovernor.policy.smart_upgrade_target", pos.getX(), pos.getY(), pos.getZ()),
                Component.translatable("com.colonygovernor.policy.smart_upgrade_why", reason),
                priority,
                c -> ColonyFacade.requestBuildingUpgrade(c, pos)
        );
    }

    private static IBuilding findUpgradeableHouse(IColony colony, int maxBuilderLevel) {
        return findLowestUpgradeableByKey(colony, Math.min(3, maxBuilderLevel), "citizen", "residence", "house");
    }

    private static IBuilding findLowestUpgradeableByKey(IColony colony, int maxTargetLevel, String... keyParts) {
        if (maxTargetLevel < 2) {
            return null;
        }
        IBuilding best = null;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!ColonyFacade.isBuiltAndActive(b)) continue;
            int lvl = b.getBuildingLevel();
            if (lvl >= maxTargetLevel || lvl >= 5 || ColonyFacade.hasWorkOrderFor(colony, b.getPosition())) {
                continue;
            }
            if (!matchesAnyKey(b, keyParts)) continue;
            if (best == null || lvl < best.getBuildingLevel()) {
                best = b;
            }
        }
        return best;
    }

    private static boolean hasActiveWorkOrderOnKey(IColony colony, String... keyParts) {
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null || !ColonyFacade.hasWorkOrderFor(colony, b.getPosition())) continue;
            if (matchesAnyKey(b, keyParts)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesAnyKey(IBuilding b, String... keyParts) {
        String cls = b.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        String disp = b.getBuildingDisplayName() != null ? b.getBuildingDisplayName().toLowerCase(Locale.ROOT) : "";
        String sch = b.getSchematicName() != null ? b.getSchematicName().toLowerCase(Locale.ROOT) : "";
        if (cls.contains("tavern") || sch.contains("tavern")) {
            return false;
        }
        for (String kp : keyParts) {
            if (kp == null || kp.isBlank()) continue;
            String k = kp.toLowerCase(Locale.ROOT);
            if (cls.contains(k) || disp.contains(k) || sch.contains(k)) {
                return true;
            }
        }
        return false;
    }
}
