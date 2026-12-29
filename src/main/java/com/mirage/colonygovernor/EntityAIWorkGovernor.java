package com.mirage.colonygovernor;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.ITownHall;
import com.minecolonies.api.entity.ai.statemachine.AITarget;
import com.minecolonies.api.entity.ai.statemachine.states.AIWorkerState;
import com.minecolonies.api.entity.ai.statemachine.states.IAIState;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingTownHall;
import com.minecolonies.core.entity.ai.workers.AbstractEntityAIBasic;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.core.GovernorTools;
import com.mirage.colonygovernor.core.GovernorWorkshopQueue;
import com.mirage.colonygovernor.core.GovernorWorkshopQueue.TaskPhase;
import com.mirage.colonygovernor.core.GovernorWorkshopQueue.WorkshopTask;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * IA physique du citoyen Gouverneur (v1.6.1) :
 * - Anime physiquement l'Atelier & les Livraisons :
 *   1. Craft : marche jusqu'a la Table de craft (HdV), fait face, tient le materiau en main,
 *      effectue des mouvements de bras + son de fabrication pendant ~3s.
 *   2. Livraison : tient l'item reel en main (buches, cobblestone, outils, escaliers...),
 *      marche vers le Batisseur/travailleur, geste de remise + son de depot et cloture de requete.
 * - Hors taches d'atelier, effectue ses tournees d'inspection avec le Registre du Gouverneur en main.
 */
public class EntityAIWorkGovernor extends AbstractEntityAIBasic<JobGovernor, BuildingTownHall> {

    private static final int TOWN_HALL_PAUSE_STEPS = 16;
    private static final int INSPECT_PAUSE_STEPS = 7;
    private static final int MAX_WALK_STEPS = 85;
    private static final int MAX_WORKSHOP_WALK_STEPS = 22;
    private static final int CRAFT_ANIM_STEPS = 3;
    private static final int DELIVER_ANIM_STEPS = 2;
    private static final double MAX_INSPECT_DIST_SQ = 140.0 * 140.0;
    private static final int RECENT_HISTORY_LIMIT = 8;

    private enum PatrolPhase {
        RETURN_HOME,
        AT_TOWN_HALL,
        WALK_TO_TARGET,
        INSPECT_TARGET
    }

    private final JobGovernor governorJob;
    private final Deque<BlockPos> recentVisited = new ArrayDeque<>();

    private PatrolPhase phase = PatrolPhase.RETURN_HOME;
    private BlockPos currentTargetPos = null;
    private int phaseSteps = 0;
    private int stopsThisRound = 0;

    public EntityAIWorkGovernor(@NotNull JobGovernor job) {
        super(job);
        this.governorJob = job;
        super.registerTargets(
                new AITarget<IAIState>(AIWorkerState.IDLE, () -> AIWorkerState.START_WORKING, 20),
                new AITarget<IAIState>(AIWorkerState.START_WORKING, this::doGovernorWork, 20)
        );
    }

    @Override
    public Class<BuildingTownHall> getExpectedBuildingClass() {
        return BuildingTownHall.class;
    }

    private IAIState doGovernorWork() {
        IColony colony = building != null ? building.getColony() : null;
        if (colony == null || !GovernorManager.isEnabled(colony)) {
            currentTargetPos = null;
            phase = PatrolPhase.RETURN_HOME;
            phaseSteps = 0;
            clearHeldItem();
            walkToBuilding();
            return AIWorkerState.START_WORKING;
        }

        // Priorite absolue aux taches d'Atelier & Livraison en cours (avec animations!)
        WorkshopTask task = GovernorWorkshopQueue.activeOrNext(colony);
        if (task != null) {
            stepWorkshopTask(colony, task);
            return AIWorkerState.START_WORKING;
        }

        ensureHoldingLedger();

        switch (phase) {
            case RETURN_HOME -> {
                GovernorWorkshopQueue.setPatrolActivityIfIdle(colony,
                        Component.translatable("com.colonygovernor.activity.returning_th"));
                if (walkToBuilding()) {
                    phaseSteps++;
                    if (phaseSteps > MAX_WALK_STEPS) {
                        phase = PatrolPhase.AT_TOWN_HALL;
                        phaseSteps = 0;
                    }
                } else {
                    phase = PatrolPhase.AT_TOWN_HALL;
                    phaseSteps = 0;
                    stopsThisRound = 0;
                }
            }
            case AT_TOWN_HALL -> {
                GovernorWorkshopQueue.setPatrolActivityIfIdle(colony,
                        Component.translatable("com.colonygovernor.activity.at_townhall"));
                phaseSteps++;
                if (phaseSteps >= TOWN_HALL_PAUSE_STEPS) {
                    IBuilding next = pickNextInspectionTarget(colony);
                    if (next != null) {
                        currentTargetPos = next.getPosition();
                        phase = PatrolPhase.WALK_TO_TARGET;
                        phaseSteps = 0;
                    } else {
                        phaseSteps = 0;
                    }
                }
            }
            case WALK_TO_TARGET -> {
                IBuilding target = currentTargetPos != null
                        ? colony.getServerBuildingManager().getBuildings().get(currentTargetPos)
                        : null;
                if (target == null) {
                    currentTargetPos = null;
                    phase = PatrolPhase.RETURN_HOME;
                    phaseSteps = 0;
                    return AIWorkerState.START_WORKING;
                }
                GovernorWorkshopQueue.setPatrolActivityIfIdle(colony,
                        Component.translatable("com.colonygovernor.activity.inspecting", ColonyFacade.buildingDisplayName(target)));
                phaseSteps++;
                if (phaseSteps > MAX_WALK_STEPS) {
                    rememberVisited(currentTargetPos);
                    currentTargetPos = null;
                    phase = PatrolPhase.RETURN_HOME;
                    phaseSteps = 0;
                    return AIWorkerState.START_WORKING;
                }
                if (!walkToBuilding(target)) {
                    phase = PatrolPhase.INSPECT_TARGET;
                    phaseSteps = 0;
                    lookAtPos(target.getPosition());
                }
            }
            case INSPECT_TARGET -> {
                if (currentTargetPos != null) {
                    lookAtPos(currentTargetPos);
                }
                phaseSteps++;
                if (phaseSteps >= INSPECT_PAUSE_STEPS) {
                    if (currentTargetPos != null) {
                        rememberVisited(currentTargetPos);
                    }
                    stopsThisRound++;
                    currentTargetPos = null;
                    phaseSteps = 0;
                    if (stopsThisRound < 2) {
                        IBuilding next = pickNextInspectionTarget(colony);
                        if (next != null) {
                            currentTargetPos = next.getPosition();
                            phase = PatrolPhase.WALK_TO_TARGET;
                            return AIWorkerState.START_WORKING;
                        }
                    }
                    phase = PatrolPhase.RETURN_HOME;
                }
            }
        }
        return AIWorkerState.START_WORKING;
    }

    private void stepWorkshopTask(IColony colony, WorkshopTask task) {
        switch (task.phase) {
            case QUEUED -> {
                task.phaseSteps = 0;
                if (task.needsCraft) {
                    task.phase = TaskPhase.WALK_TO_BENCH;
                    Item rawPreview = task.craftPlan != null ? task.craftPlan.firstRawInput() : task.outputItem;
                    if (rawPreview != null) {
                        holdItem(new ItemStack(rawPreview, 1));
                    }
                } else {
                    if (!GovernorWorkshopQueue.pickupFromStorage(colony, task)) {
                        GovernorWorkshopQueue.failAndReleaseActive(colony, task);
                        return;
                    }
                    holdItem(task.carriedStack);
                    task.phase = TaskPhase.WALK_TO_TARGET;
                }
            }
            case WALK_TO_BENCH -> {
                task.phaseSteps++;
                boolean stillWalking = walkToBuilding();
                if (!stillWalking || task.phaseSteps >= 12) {
                    task.phase = TaskPhase.CRAFTING;
                    task.phaseSteps = 0;
                }
            }
            case CRAFTING -> {
                BlockPos benchPos = GovernorTools.findCraftingTableOrTownHallPos(colony);
                lookAtPos(benchPos != null ? benchPos : building.getPosition());
                swingMainHand();
                task.phaseSteps++;
                if (task.phaseSteps < CRAFT_ANIM_STEPS) {
                    playSound(SoundEvents.WOOD_HIT, 0.45f, 0.9f + 0.12f * task.phaseSteps);
                } else {
                    if (!GovernorWorkshopQueue.executeCraftStep(colony, task)) {
                        GovernorWorkshopQueue.failAndReleaseActive(colony, task);
                        return;
                    }
                    playSound(SoundEvents.VILLAGER_WORK_TOOLSMITH, 0.5f, 1.05f);
                    holdItem(task.carriedStack);
                    task.phase = task.depositOnly ? TaskPhase.DELIVERING : TaskPhase.WALK_TO_TARGET;
                    task.phaseSteps = 0;
                }
            }
            case WALK_TO_TARGET -> {
                if (!task.carriedStack.isEmpty()) {
                    holdItem(task.carriedStack);
                }
                IBuilding target = colony.getServerBuildingManager().getBuildings().get(task.targetBuildingPos);
                if (target == null) {
                    GovernorWorkshopQueue.failAndReleaseActive(colony, task);
                    return;
                }
                task.phaseSteps++;
                boolean stillWalking = walkToBuilding(target);
                if (!stillWalking || task.phaseSteps >= MAX_WORKSHOP_WALK_STEPS) {
                    task.phase = TaskPhase.DELIVERING;
                    task.phaseSteps = 0;
                    lookAtPos(target.getPosition());
                }
            }
            case DELIVERING -> {
                lookAtPos(task.targetBuildingPos);
                swingMainHand();
                task.phaseSteps++;
                if (task.phaseSteps >= DELIVER_ANIM_STEPS) {
                    playSound(SoundEvents.ITEM_PICKUP, 0.55f, 1.0f);
                    GovernorWorkshopQueue.completeDelivery(colony, task);
                    ensureHoldingLedger();
                }
            }
        }
    }

    private IBuilding pickNextInspectionTarget(IColony colony) {
        if (building == null) {
            return null;
        }
        BlockPos thPos = building.getPosition();
        List<IBuilding> workOrderSites = new ArrayList<>();
        List<IBuilding> warehouses = new ArrayList<>();
        List<IBuilding> activeOthers = new ArrayList<>();

        for (IBuilding candidate : colony.getServerBuildingManager().getBuildings().values()) {
            if (candidate == null || candidate instanceof ITownHall) {
                continue;
            }
            BlockPos pos = candidate.getPosition();
            if (pos.equals(thPos) || pos.distSqr(thPos) > MAX_INSPECT_DIST_SQ) {
                continue;
            }
            if (recentVisited.contains(pos)) {
                continue;
            }
            if (ColonyFacade.hasWorkOrderFor(colony, pos)) {
                workOrderSites.add(candidate);
            } else if (ColonyFacade.isWarehouseBuilding(candidate) && ColonyFacade.isBuiltAndActive(candidate)) {
                warehouses.add(candidate);
            } else if (ColonyFacade.isBuiltAndActive(candidate)) {
                activeOthers.add(candidate);
            }
        }

        if (!workOrderSites.isEmpty()) {
            return workOrderSites.get(0);
        }
        if (!warehouses.isEmpty()) {
            return warehouses.get(0);
        }
        if (!activeOthers.isEmpty()) {
            return activeOthers.get(0);
        }
        if (!recentVisited.isEmpty()) {
            recentVisited.clear();
        }
        return null;
    }

    private void rememberVisited(BlockPos pos) {
        if (pos == null) return;
        recentVisited.remove(pos);
        recentVisited.addLast(pos);
        while (recentVisited.size() > RECENT_HISTORY_LIMIT) {
            recentVisited.removeFirst();
        }
    }

    private void holdItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        governorJob.getCitizen().getEntity().ifPresent(entity -> {
            ItemStack preview = stack.copy();
            preview.setCount(1);
            entity.setItemInHand(InteractionHand.MAIN_HAND, preview);
        });
    }

    private void swingMainHand() {
        governorJob.getCitizen().getEntity().ifPresent(entity ->
                entity.swing(InteractionHand.MAIN_HAND));
    }

    private void playSound(SoundEvent sound, float volume, float pitch) {
        if (sound == null) return;
        governorJob.getCitizen().getEntity().ifPresent(entity ->
                entity.level().playSound(null, entity.blockPosition(), sound, SoundSource.NEUTRAL, volume, pitch));
    }

    private void ensureHoldingLedger() {
        governorJob.getCitizen().getEntity().ifPresent(entity -> {
            Item ledgerItem = ForgeRegistries.ITEMS.getValue(
                    ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "governor_ledger"));
            Item targetItem = ledgerItem != null ? ledgerItem : Items.WRITABLE_BOOK;
            ItemStack held = entity.getMainHandItem();
            if (held.isEmpty() || held.getItem() != targetItem) {
                entity.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(targetItem));
            }
        });
    }

    private void clearHeldItem() {
        governorJob.getCitizen().getEntity().ifPresent(entity ->
                entity.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY));
    }

    private void lookAtPos(BlockPos target) {
        if (target == null) return;
        governorJob.getCitizen().getEntity().ifPresent(entity ->
                entity.getLookControl().setLookAt(target.getX() + 0.5, target.getY() + 1.2, target.getZ() + 0.5));
    }
}
