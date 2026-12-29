package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.core.colony.buildings.modules.BedHandlingModule;
import com.minecolonies.core.colony.buildings.modules.FurnaceUserModule;
import com.minecolonies.core.colony.buildings.modules.LivingBuildingModule;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.AbstractFurnaceBlock;

import java.util.ArrayList;
import java.util.List;

/**
 * Politique de reparation strictement fonctionnelle (v1.4) :
 * - Ne declenche JAMAIS de reparation pour des degats esthetiques (murs, toits, vitres, decos).
 * - Ne lance rien pendant un raid actif (evite d'exposer les Batisseurs).
 * - Declenche une reparation uniquement si le fonctionnement meme du batiment est casse :
 *   1. Bloc de hutte detruit (air a la position du batiment).
 *   2. Logement (LivingBuildingModule + BedHandlingModule) dont les lits sont detruits
 *      (0 lit valide ou moins de lits valides que d'habitants assignes).
 *   3. Batiment a fours (FurnaceUserModule : Cuisinier, Boulanger, Fondeur...) sans aucun four intact.
 *   4. Entrepot (Warehouse) sans aucun rack/conteneur fonctionnel.
 */
public final class FunctionalRepairPolicy implements GovernorPolicy {

    @Override
    public String id() {
        return "functional_repair";
    }

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        if (colony == null || RaidCrisisManager.isUnderRaid(colony)) {
            return List.of();
        }
        if (ColonyFacade.highestBuilderLevel(colony) <= 0) {
            return List.of();
        }
        if (!(colony.getWorld() instanceof ServerLevel level)) {
            return List.of();
        }

        List<GovernorAction> actions = new ArrayList<>();
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!ColonyFacade.isBuiltAndActive(b)) {
                continue;
            }
            BlockPos pos = b.getPosition();
            if (!level.isLoaded(pos) || ColonyFacade.hasWorkOrderFor(colony, pos)) {
                continue;
            }

            Component failureReason = detectFunctionalFailure(level, b);
            if (failureReason == null) {
                continue;
            }

            Component bName = ColonyFacade.buildingDisplayName(b);
            actions.add(new GovernorAction(
                    id(),
                    "repair:" + pos.asLong(),
                    Component.translatable("com.colonygovernor.policy.repair_summary", bName, failureReason),
                    Component.translatable("com.colonygovernor.policy.repair_title", bName),
                    Component.translatable("com.colonygovernor.policy.repair_target", pos.getX(), pos.getY(), pos.getZ()),
                    Component.translatable("com.colonygovernor.policy.repair_why", failureReason),
                    91,
                    targetColony -> requestBuildingRepair(targetColony, pos)
            ));
            if (actions.size() >= 2) {
                break;
            }
        }
        return actions;
    }

    private static Component detectFunctionalFailure(ServerLevel level, IBuilding building) {
        BlockPos hutPos = building.getPosition();

        // 1. Bloc de hutte manquant
        if (level.getBlockState(hutPos).isAir()) {
            return Component.translatable("com.colonygovernor.repair.reason.hut_block");
        }

        LivingBuildingModule livingMod = null;
        BedHandlingModule bedMod = null;
        FurnaceUserModule furnaceMod = null;

        for (var mod : building.getModules()) {
            if (mod instanceof LivingBuildingModule lm) {
                livingMod = lm;
            } else if (mod instanceof BedHandlingModule bm) {
                bedMod = bm;
            } else if (mod instanceof FurnaceUserModule fm) {
                furnaceMod = fm;
            }
        }

        // 2. Logement : lits detruits (uniquement si tous les blocs enregistres sont charges)
        if (livingMod != null && bedMod != null) {
            List<BlockPos> registeredBeds = bedMod.getRegisteredBlocks();
            int assigned = livingMod.getAssignedCitizen().size();
            if (registeredBeds.isEmpty()) {
                return Component.translatable("com.colonygovernor.repair.reason.beds");
            }
            int validBeds = 0;
            boolean allLoaded = true;
            for (BlockPos bp : registeredBeds) {
                if (!level.isLoaded(bp)) {
                    allLoaded = false;
                    break;
                }
                if (level.getBlockState(bp).is(BlockTags.BEDS)) {
                    validBeds++;
                }
            }
            if (allLoaded && (validBeds == 0 || (assigned > 0 && validBeds < assigned))) {
                return Component.translatable("com.colonygovernor.repair.reason.beds");
            }
        }

        // 3. Batiment dependant de fours (Cuisinier, Boulanger, Fondeur...) : 0 four intact
        if (furnaceMod != null) {
            List<BlockPos> furnaces = furnaceMod.getFurnaces();
            if (furnaces.isEmpty()) {
                return Component.translatable("com.colonygovernor.repair.reason.furnaces");
            }
            int validFurnaces = 0;
            boolean allLoaded = true;
            for (BlockPos fp : furnaces) {
                if (!level.isLoaded(fp)) {
                    allLoaded = false;
                    break;
                }
                if (level.getBlockState(fp).getBlock() instanceof AbstractFurnaceBlock) {
                    validFurnaces++;
                }
            }
            if (allLoaded && validFurnaces == 0) {
                return Component.translatable("com.colonygovernor.repair.reason.furnaces");
            }
        }

        // 4. Entrepot : aucun rack/conteneur fonctionnel
        if (ColonyFacade.isWarehouseBuilding(building)) {
            List<BlockPos> containers = building.getContainers();
            int nonHutChecked = 0;
            int validRacks = 0;
            boolean allLoaded = true;
            for (BlockPos cp : containers) {
                if (cp.equals(hutPos)) {
                    continue;
                }
                if (!level.isLoaded(cp)) {
                    allLoaded = false;
                    break;
                }
                nonHutChecked++;
                if (level.getBlockEntity(cp) != null) {
                    validRacks++;
                }
            }
            if (allLoaded && (nonHutChecked == 0 || validRacks == 0)) {
                return Component.translatable("com.colonygovernor.repair.reason.racks");
            }
        }

        return null;
    }

    private static int requestBuildingRepair(IColony colony, BlockPos pos) {
        IBuilding b = colony.getServerBuildingManager().getBuilding(pos);
        if (b == null || !ColonyFacade.isBuiltAndActive(b) || ColonyFacade.hasWorkOrderFor(colony, pos)) {
            return 0;
        }
        b.requestRepair(BlockPos.ZERO);
        return ColonyFacade.hasWorkOrderFor(colony, pos) ? 1 : 0;
    }
}
