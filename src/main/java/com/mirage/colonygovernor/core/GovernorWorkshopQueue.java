package com.mirage.colonygovernor.core;

import com.google.common.reflect.TypeToken;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.requestsystem.manager.IRequestManager;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.request.RequestState;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import com.minecolonies.api.colony.requestsystem.requestable.StackList;
import com.minecolonies.api.colony.requestsystem.resolver.IRequestResolver;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.mirage.colonygovernor.ColonyGovernorMod;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * File d'execution physique, reconciliation de requetes & suivi d'activite du Gouverneur (v1.6.3) :
 * - Cloture TOUTES les requetes ouvertes correspondantes (ASSIGNED, CREATED, IN_PROGRESS...)
 *   au lieu de dependre uniquement de AbstractBuilding.overruleNextOpenRequestWithStack().
 * - Maintient un registre temporaire (3 min) des livraisons effectuees afin de reconcilier
 *   proprement les requetes doublons ouvertes par le Batisseur pour des blocs deja deposes dans son coffre.
 * - Gere les taches alreadyDelivered (sans animation inutile ni double retrait en stock).
 */
public final class GovernorWorkshopQueue {

    public enum TaskPhase {
        QUEUED,
        WALK_TO_BENCH,
        CRAFTING,
        WALK_TO_TARGET,
        DELIVERING
    }

    public record CraftPlan(
            Item outputItem,
            int producedCount,
            Map<Item, Integer> rawInputs,
            Map<Item, Integer> leftoverOutputs
    ) {
        public Item firstRawInput() {
            for (Item it : rawInputs.keySet()) {
                return it;
            }
            return outputItem;
        }
    }

    private static final class RecentDelivery {
        int remainingCount;
        long tick;

        RecentDelivery(int remainingCount, long tick) {
            this.remainingCount = remainingCount;
            this.tick = tick;
        }
    }

    public static final class WorkshopTask {
        public final UUID id = UUID.randomUUID();
        public final IToken<?> requestToken;
        public final BlockPos targetBuildingPos;
        public final Component targetBuildingName;
        public final Item outputItem;
        public final int desiredCount;
        public final boolean needsCraft;
        public final CraftPlan craftPlan;
        public final Predicate<ItemStack> directMatcher;
        public final long createdTick;
        public final boolean alreadyDelivered;
        public final boolean depositOnly;

        public TaskPhase phase = TaskPhase.QUEUED;
        public int phaseSteps = 0;
        public ItemStack carriedStack = ItemStack.EMPTY;

        public WorkshopTask(
                IToken<?> requestToken,
                BlockPos targetBuildingPos,
                Component targetBuildingName,
                Item outputItem,
                int desiredCount,
                boolean needsCraft,
                CraftPlan craftPlan,
                Predicate<ItemStack> directMatcher,
                long createdTick
        ) {
            this(requestToken, targetBuildingPos, targetBuildingName, outputItem, desiredCount,
                    needsCraft, craftPlan, directMatcher, createdTick, false);
        }

        public WorkshopTask(
                IToken<?> requestToken,
                BlockPos targetBuildingPos,
                Component targetBuildingName,
                Item outputItem,
                int desiredCount,
                boolean needsCraft,
                CraftPlan craftPlan,
                Predicate<ItemStack> directMatcher,
                long createdTick,
                boolean alreadyDelivered
        ) {
            this(requestToken, targetBuildingPos, targetBuildingName, outputItem, desiredCount,
                    needsCraft, craftPlan, directMatcher, createdTick, alreadyDelivered, false);
        }

        public WorkshopTask(
                IToken<?> requestToken,
                BlockPos targetBuildingPos,
                Component targetBuildingName,
                Item outputItem,
                int desiredCount,
                boolean needsCraft,
                CraftPlan craftPlan,
                Predicate<ItemStack> directMatcher,
                long createdTick,
                boolean alreadyDelivered,
                boolean depositOnly
        ) {
            this.requestToken = requestToken;
            this.targetBuildingPos = targetBuildingPos;
            this.targetBuildingName = targetBuildingName;
            this.outputItem = outputItem;
            this.desiredCount = Math.max(1, desiredCount);
            this.needsCraft = needsCraft;
            this.craftPlan = craftPlan;
            this.directMatcher = directMatcher;
            this.createdTick = createdTick;
            this.alreadyDelivered = alreadyDelivered;
            this.depositOnly = depositOnly;
        }
    }

    private static final int MAX_QUEUE_SIZE = 16;
    private static final long FAILSAFE_TIMEOUT_TICKS = 20L * 35L;
    private static final long RECENT_DELIVERY_TTL_TICKS = 20L * 180L; // 3 minutes

    private static final class ColonyQueue {
        final Deque<WorkshopTask> tasks = new ArrayDeque<>();
        final Map<BlockPos, Map<Item, RecentDelivery>> recentDeliveries = new HashMap<>();
        WorkshopTask active = null;
        Component liveActivity = Component.translatable("com.colonygovernor.activity.idle");
        Component workshopDiagnostic = Component.empty();
        long lastActivityTick = 0L;
    }

    private static final Map<String, ColonyQueue> QUEUES = new ConcurrentHashMap<>();

    private GovernorWorkshopQueue() {
    }

    private static ColonyQueue queueOf(IColony colony) {
        return QUEUES.computeIfAbsent(ColonyFacade.keyOf(colony), k -> new ColonyQueue());
    }

    public static boolean hasTaskForRequest(IColony colony, IToken<?> requestToken) {
        if (colony == null || requestToken == null) return false;
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            if (q.active != null && requestToken.equals(q.active.requestToken)) {
                return true;
            }
            for (WorkshopTask t : q.tasks) {
                if (requestToken.equals(t.requestToken)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean hasTaskForBuildingAndItem(IColony colony, BlockPos buildingPos, Item item) {
        if (colony == null || buildingPos == null || item == null) return false;
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            if (q.active != null && buildingPos.equals(q.active.targetBuildingPos) && item == q.active.outputItem) {
                return true;
            }
            for (WorkshopTask t : q.tasks) {
                if (buildingPos.equals(t.targetBuildingPos) && item == t.outputItem) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Verifie si le Gouverneur vient recemment de deposer cet item dans le batiment
     * et que la quantite demandee est toujours physiquement presente dans le coffre de hutte.
     */
    public static Item findRecentDeliveryCover(IColony colony, IBuilding target, IDeliverable deliverable, int neededCount) {
        if (colony == null || target == null || deliverable == null || neededCount <= 0) {
            return null;
        }
        long now = ColonyFacade.gameTime(colony);
        BlockPos pos = target.getPosition();
        List<Item> matchingItems = new ArrayList<>();
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            pruneExpiredDeliveries(q, now);
            Map<Item, RecentDelivery> byItem = q.recentDeliveries.get(pos);
            if (byItem == null || byItem.isEmpty()) {
                return null;
            }
            for (Map.Entry<Item, RecentDelivery> e : byItem.entrySet()) {
                if (e.getValue().remainingCount >= neededCount
                        && deliverable.matches(new ItemStack(e.getKey(), 1))) {
                    matchingItems.add(e.getKey());
                }
            }
        }
        for (Item item : matchingItems) {
            if (GovernorTools.countPhysicalItemInBuilding(colony, target, item) >= neededCount) {
                return item;
            }
        }
        return null;
    }

    private static void recordRecentDelivery(IColony colony, BlockPos pos, Item item, int count) {
        if (colony == null || pos == null || item == null || count <= 0) {
            return;
        }
        long now = ColonyFacade.gameTime(colony);
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            pruneExpiredDeliveries(q, now);
            Map<Item, RecentDelivery> byItem = q.recentDeliveries.computeIfAbsent(pos, k -> new HashMap<>());
            RecentDelivery prev = byItem.get(item);
            if (prev != null) {
                prev.remainingCount += count;
                prev.tick = now;
            } else {
                byItem.put(item, new RecentDelivery(count, now));
            }
        }
    }

    private static void consumeRecentDelivery(IColony colony, BlockPos pos, Item item, int count) {
        if (colony == null || pos == null || item == null || count <= 0) {
            return;
        }
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            Map<Item, RecentDelivery> byItem = q.recentDeliveries.get(pos);
            if (byItem == null) return;
            RecentDelivery entry = byItem.get(item);
            if (entry == null) return;
            entry.remainingCount -= count;
            if (entry.remainingCount <= 0) {
                byItem.remove(item);
            }
            if (byItem.isEmpty()) {
                q.recentDeliveries.remove(pos);
            }
        }
    }

    private static void pruneExpiredDeliveries(ColonyQueue q, long now) {
        Iterator<Map.Entry<BlockPos, Map<Item, RecentDelivery>>> bIt = q.recentDeliveries.entrySet().iterator();
        while (bIt.hasNext()) {
            Map<Item, RecentDelivery> map = bIt.next().getValue();
            map.entrySet().removeIf(e -> now - e.getValue().tick > RECENT_DELIVERY_TTL_TICKS || e.getValue().remainingCount <= 0);
            if (map.isEmpty()) {
                bIt.remove();
            }
        }
    }


    public static boolean hasAnyTaskForItem(IColony colony, Item item) {
        if (colony == null || item == null) return false;
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            if (q.active != null && item == q.active.outputItem) {
                return true;
            }
            for (WorkshopTask t : q.tasks) {
                if (item == t.outputItem) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean isQueueFull(IColony colony) {
        if (colony == null) return true;
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            return q.tasks.size() >= MAX_QUEUE_SIZE;
        }
    }

    /**
     * Reserve les matieres premieres des crafts en attente ET les items des livraisons directes
     * en file d'attente (evite tout double-engagement du meme stock).
     */
    public static Map<Item, Integer> reservedRawInputs(IColony colony) {
        Map<Item, Integer> reserved = new HashMap<>();
        if (colony == null) return reserved;
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            if (q.active != null) {
                accumulateReserved(reserved, q.active);
            }
            for (WorkshopTask t : q.tasks) {
                accumulateReserved(reserved, t);
            }
        }
        return reserved;
    }

    private static void accumulateReserved(Map<Item, Integer> reserved, WorkshopTask t) {
        if (t == null || t.alreadyDelivered || !t.carriedStack.isEmpty()) {
            return;
        }
        if (t.needsCraft && t.craftPlan != null) {
            for (Map.Entry<Item, Integer> e : t.craftPlan.rawInputs().entrySet()) {
                if (e.getKey() != null && e.getValue() > 0) {
                    reserved.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
        } else if (!t.needsCraft && t.outputItem != null && t.desiredCount > 0) {
            reserved.merge(t.outputItem, t.desiredCount, Integer::sum);
        }
    }

    /** Retourne les predicats des livraisons directes d'outils encore en attente de retrait en stock. */
    public static List<Predicate<ItemStack>> pendingDirectMatchers(IColony colony) {
        List<Predicate<ItemStack>> matchers = new ArrayList<>();
        if (colony == null) return matchers;
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            if (q.active != null && !q.active.needsCraft && !q.active.alreadyDelivered
                    && q.active.carriedStack.isEmpty() && q.active.directMatcher != null) {
                matchers.add(q.active.directMatcher);
            }
            for (WorkshopTask t : q.tasks) {
                if (!t.needsCraft && !t.alreadyDelivered && t.carriedStack.isEmpty() && t.directMatcher != null) {
                    matchers.add(t.directMatcher);
                }
            }
        }
        return matchers;
    }

    /** Annule la tache active, restitue tout item porte, ET libere la requete MineColonies associee. */
    public static void failAndReleaseActive(IColony colony, WorkshopTask task) {
        if (colony == null || task == null) return;
        releaseRequestIfFailed(colony, task);
        finishOrAbortActive(colony, task);
    }

    public static boolean enqueue(IColony colony, WorkshopTask task) {
        if (colony == null || task == null) return false;
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            if (task.requestToken != null && hasTaskForRequest(colony, task.requestToken)) {
                return false;
            }
            if (task.requestToken == null && hasTaskForBuildingAndItem(colony, task.targetBuildingPos, task.outputItem)) {
                return false;
            }
            if (q.tasks.size() >= MAX_QUEUE_SIZE) {
                return false;
            }
            q.tasks.addLast(task);
            if (q.active == null && !task.alreadyDelivered) {
                q.liveActivity = describeTask(task, false);
                q.lastActivityTick = ColonyFacade.gameTime(colony);
            }
        }
        return true;
    }

    /** Retourne la tache physique active (skippe les reconciliations alreadyDelivered gerees par tickFailSafe). */
    public static WorkshopTask activeOrNext(IColony colony) {
        if (colony == null) return null;
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            if (q.active != null && !q.active.alreadyDelivered) {
                return q.active;
            }
            if (q.active == null) {
                for (WorkshopTask t : q.tasks) {
                    if (!t.alreadyDelivered) {
                        q.tasks.remove(t);
                        q.active = t;
                        return q.active;
                    }
                }
            }
            return null;
        }
    }

    /** Annule une tache liee a une requete annulee par MineColonies et rend tout item en main au stock. */
    public static void cancelByRequest(IColony colony, IToken<?> requestToken) {
        if (colony == null || requestToken == null) return;
        List<ItemStack> refunds = new ArrayList<>();
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            if (q.active != null && requestToken.equals(q.active.requestToken)) {
                if (!q.active.carriedStack.isEmpty()) {
                    refunds.add(q.active.carriedStack);
                    q.active.carriedStack = ItemStack.EMPTY;
                }
                q.active = null;
            }
            Iterator<WorkshopTask> it = q.tasks.iterator();
            while (it.hasNext()) {
                WorkshopTask t = it.next();
                if (requestToken.equals(t.requestToken)) {
                    if (!t.carriedStack.isEmpty()) {
                        refunds.add(t.carriedStack);
                        t.carriedStack = ItemStack.EMPTY;
                    }
                    it.remove();
                }
            }
        }
        for (ItemStack refund : refunds) {
            GovernorTools.depositOrFallback(colony, refund);
        }
    }

    /** Retire la tache active apres echec ou fin, en restituant tout reste dans l'HdV/Entrepot. */
    public static void finishOrAbortActive(IColony colony, WorkshopTask task) {
        if (colony == null || task == null) return;
        ItemStack refund = ItemStack.EMPTY;
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            if (q.active == task) {
                refund = task.carriedStack;
                task.carriedStack = ItemStack.EMPTY;
                q.active = null;
            } else {
                q.tasks.remove(task);
            }
        }
        if (!refund.isEmpty()) {
            GovernorTools.depositOrFallback(colony, refund);
        }
    }

    /** Etape 1 (Craft survie) : consomme les matieres premieres et place le produit fini dans task.carriedStack. */
    public static boolean executeCraftStep(IColony colony, WorkshopTask task) {
        if (colony == null || task == null || !task.needsCraft || task.craftPlan == null) {
            return false;
        }
        if (!task.carriedStack.isEmpty()) {
            return true;
        }
        CraftPlan plan = task.craftPlan;
        for (Map.Entry<Item, Integer> req : plan.rawInputs().entrySet()) {
            if (req.getValue() > 0 && GovernorTools.countItem(colony, req.getKey()) < req.getValue()) {
                return false;
            }
        }
        List<ItemStack> consumed = new ArrayList<>();
        for (Map.Entry<Item, Integer> req : plan.rawInputs().entrySet()) {
            int amt = req.getValue();
            if (amt <= 0) continue;
            if (!GovernorTools.consumeItem(colony, req.getKey(), amt)) {
                for (ItemStack back : consumed) {
                    GovernorTools.depositOrFallback(colony, back);
                }
                return false;
            }
            consumed.add(new ItemStack(req.getKey(), amt));
        }

        for (Map.Entry<Item, Integer> extra : plan.leftoverOutputs().entrySet()) {
            if (extra.getValue() > 0) {
                GovernorTools.depositOrFallback(colony, new ItemStack(extra.getKey(), extra.getValue()));
            }
        }

        task.carriedStack = new ItemStack(plan.outputItem(), plan.producedCount());
        setLiveActivity(colony, Component.translatable("com.colonygovernor.activity.delivering",
                task.carriedStack.getCount(), task.carriedStack.getHoverName(), task.targetBuildingName));
        return true;
    }

    /** Etape 1b (Livraison directe) : preleve l'item dans l'HdV/Entrepot pour le mettre en main du Gouverneur. */
    public static boolean pickupFromStorage(IColony colony, WorkshopTask task) {
        if (colony == null || task == null) return false;
        if (!task.carriedStack.isEmpty()) {
            return true;
        }
        if (task.directMatcher != null) {
            List<ItemStack> pulled = GovernorTools.extractMatching(colony, task.directMatcher, task.desiredCount);
            if (pulled.isEmpty()) {
                return false;
            }
            task.carriedStack = pulled.get(0);
            for (int i = 1; i < pulled.size(); i++) {
                ItemStack extra = pulled.get(i);
                if (ItemStack.isSameItemSameTags(task.carriedStack, extra)) {
                    task.carriedStack.grow(extra.getCount());
                } else {
                    GovernorTools.depositOrFallback(colony, extra);
                }
            }
        } else if (task.outputItem != null) {
            int avail = GovernorTools.countItem(colony, task.outputItem);
            int qty = Math.min(task.desiredCount, avail);
            if (qty <= 0 || !GovernorTools.consumeItem(colony, task.outputItem, qty)) {
                return false;
            }
            task.carriedStack = new ItemStack(task.outputItem, qty);
        }

        if (!task.carriedStack.isEmpty()) {
            setLiveActivity(colony, Component.translatable("com.colonygovernor.activity.delivering",
                    task.carriedStack.getCount(), task.carriedStack.getHoverName(), task.targetBuildingName));
            return true;
        }
        return false;
    }

    /**
     * Etape 2 (Livraison finale) : depose task.carriedStack dans le batiment demandeur,
     * cloture TOUTES les requetes MineColonies correspondantes (ou memorise le credit dans recentDeliveries),
     * logue l'operation et recompense le Gouverneur.
     */
    public static boolean completeDelivery(IColony colony, WorkshopTask task) {
        if (colony == null || task == null) return false;

        if (task.alreadyDelivered) {
            if (task.requestToken != null && task.outputItem != null) {
                ItemStack deliveredRef = new ItemStack(task.outputItem, task.desiredCount);
                if (resolveMinecoloniesRequest(colony, task.requestToken, deliveredRef)) {
                    consumeRecentDelivery(colony, task.targetBuildingPos, task.outputItem, task.desiredCount);
                }
            }
            finishOrAbortActive(colony, task);
            return true;
        }

        if (task.carriedStack.isEmpty()) {
            boolean prepared = task.needsCraft ? executeCraftStep(colony, task) : pickupFromStorage(colony, task);
            if (!prepared || task.carriedStack.isEmpty()) {
                releaseRequestIfFailed(colony, task);
                finishOrAbortActive(colony, task);
                return false;
            }
        }

        if (task.depositOnly) {
            ItemStack toStore = task.carriedStack.copy();
            ItemStack leftover = GovernorTools.depositOrFallback(colony, toStore);
            int storedCount = toStore.getCount() - leftover.getCount();
            task.carriedStack = leftover;
            finishOrAbortActive(colony, task);
            if (storedCount <= 0) {
                return false;
            }
            long now = ColonyFacade.gameTime(colony);
            Component itemName = toStore.getHoverName();
            NotificationInbox.push(colony, "hut_craft:" + now + ":" + task.id.hashCode(),
                    Component.translatable("com.colonygovernor.msg.workshop_crafted_delivered",
                            colony.getName(), storedCount, itemName, task.targetBuildingName));
            GovernorRuntime.of(colony).log(now, ColonyRuntime.LogKind.EXECUTED,
                    Component.translatable("com.colonygovernor.policy.workshop_craft_summary",
                            storedCount, itemName, task.targetBuildingName));
            ColonyFacade.rewardGovernorXp(colony, 4.0);
            setLiveActivity(colony, Component.translatable("com.colonygovernor.activity.hut_crafted",
                    storedCount, itemName));
            colony.markDirty();
            return true;
        }

        IBuilding target = colony.getServerBuildingManager().getBuildings().get(task.targetBuildingPos);
        if (target == null) {
            releaseRequestIfFailed(colony, task);
            finishOrAbortActive(colony, task);
            return false;
        }

        ItemStack toDeliver = task.carriedStack.copy();
        ItemStack leftover = GovernorTools.insertIntoBuilding(colony, target, toDeliver);
        int deliveredCount = toDeliver.getCount() - leftover.getCount();
        task.carriedStack = leftover;

        if (deliveredCount <= 0) {
            releaseRequestIfFailed(colony, task);
            finishOrAbortActive(colony, task);
            return false;
        }

        ItemStack deliveredStack = toDeliver.copy();
        deliveredStack.setCount(deliveredCount);

        int remainingCredit = deliveredCount;
        if (task.requestToken != null) {
            int used = closeOrRecordRequest(colony, task.requestToken, deliveredStack, remainingCredit);
            remainingCredit = Math.max(0, remainingCredit - used);
        }
        // Reconcilie toute autre requete ouverte du batiment correspondant au stack livre
        // (ASSIGNED, CREATED, IN_PROGRESS, Governor, Player ou Retrying!)
        if (remainingCredit > 0) {
            int usedExtra = reconcileOpenRequestsForBuilding(colony, target, task.requestToken, deliveredStack, remainingCredit);
            remainingCredit = Math.max(0, remainingCredit - usedExtra);
        }
        // Garde le credit non consomme 3 min pour absorber toute requete doublon tardive du Batisseur
        if (remainingCredit > 0) {
            recordRecentDelivery(colony, target.getPosition(), deliveredStack.getItem(), remainingCredit);
        }

        colony.markDirty();
        if (colony.getRequestManager() != null) {
            colony.getRequestManager().markDirty();
        }

        finishOrAbortActive(colony, task);

        long now = ColonyFacade.gameTime(colony);
        Component buildingName = ColonyFacade.buildingDisplayName(target);
        Component itemName = deliveredStack.getHoverName();

        Component msg = task.needsCraft
                ? Component.translatable("com.colonygovernor.msg.workshop_crafted_delivered",
                        colony.getName(), deliveredCount, itemName, buildingName)
                : Component.translatable("com.colonygovernor.msg.workshop_delivered",
                        colony.getName(), deliveredCount, itemName, buildingName);

        NotificationInbox.push(colony, "ws:" + now + ":" + task.id.hashCode(), msg);
        GovernorRuntime.of(colony).log(now, ColonyRuntime.LogKind.EXECUTED,
                task.needsCraft
                        ? Component.translatable("com.colonygovernor.policy.workshop_craft_summary",
                                deliveredCount, itemName, buildingName)
                        : Component.translatable("com.colonygovernor.policy.workshop_deliver_summary",
                                deliveredCount, itemName, buildingName));
        ColonyFacade.rewardGovernorXp(colony, task.needsCraft ? 3.0 : 1.5);

        setLiveActivity(colony, task.needsCraft
                ? Component.translatable("com.colonygovernor.activity.last_crafted", deliveredCount, itemName, buildingName)
                : Component.translatable("com.colonygovernor.activity.last_delivered", deliveredCount, itemName, buildingName));
        return true;
    }

    private static int reconcileOpenRequestsForBuilding(
            IColony colony, IBuilding target, IToken<?> skipToken, ItemStack deliveredStack, int availableCount) {
        IRequestManager rm = colony.getRequestManager();
        if (rm == null || target == null || deliveredStack.isEmpty() || availableCount <= 0) {
            return 0;
        }
        Set<IToken<?>> tokens = new LinkedHashSet<>();
        try {
            Map<TypeToken<?>, Collection<IToken<?>>> openMap = target.getOpenRequestsByRequestableType();
            if (openMap != null) {
                for (Collection<IToken<?>> col : openMap.values()) {
                    if (col != null) tokens.addAll(col);
                }
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (rm.getPlayerResolver() != null) {
                tokens.addAll(rm.getPlayerResolver().getAllAssignedRequests());
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (rm.getRetryingRequestResolver() != null) {
                tokens.addAll(rm.getRetryingRequestResolver().getAllAssignedRequests());
            }
        } catch (RuntimeException ignored) {
        }

        int usedTotal = 0;
        int remaining = availableCount;
        for (IToken<?> tok : tokens) {
            if (remaining <= 0) break;
            if (tok == null || tok.equals(skipToken)) continue;
            try {
                IRequest<?> req = rm.getRequestForToken(tok);
                if (req == null || !(req.getRequest() instanceof IDeliverable deliv)) continue;
                IBuilding owner = GovernorRequestResolver.findRequesterBuilding(colony, req);
                if (owner == null || !target.getPosition().equals(owner.getPosition())) continue;
                if (!deliv.matches(deliveredStack)) continue;
                RequestState st = req.getState();
                if (st == RequestState.COMPLETED || st == RequestState.CANCELLED
                        || st == RequestState.OVERRULED || st == RequestState.RESOLVED) {
                    continue;
                }
                int used = closeOrRecordRequest(colony, tok, deliveredStack, remaining);
                usedTotal += used;
                remaining -= used;
            } catch (RuntimeException ignored) {
            }
        }
        return usedTotal;
    }

    private static int closeOrRecordRequest(IColony colony, IToken<?> requestToken, ItemStack deliveredStack, int availableCount) {
        IRequestManager rm = colony.getRequestManager();
        if (rm == null || requestToken == null || availableCount <= 0) return 0;
        try {
            IRequest<?> req = rm.getRequestForToken(requestToken);
            if (req == null || !(req.getRequest() instanceof IDeliverable deliv)) return 0;
            RequestState st = req.getState();
            if (st == RequestState.COMPLETED || st == RequestState.CANCELLED
                    || st == RequestState.OVERRULED || st == RequestState.RESOLVED) {
                return 0;
            }
            int reqCount = Math.max(1, deliv.getCount());
            int minCount = (deliv instanceof StackList sl) ? Math.max(1, sl.getMinimumCount()) : reqCount;
            int sendQty = Math.min(availableCount, reqCount);
            ItemStack portion = deliveredStack.copy();
            portion.setCount(sendQty);

            if (sendQty >= minCount || rm.getResolverForRequest(requestToken) instanceof GovernorRequestResolver) {
                deliv.setResult(portion.copy());
                req.addDelivery(portion.copy());
                IRequestResolver<?> resolver = rm.getResolverForRequest(requestToken);
                if (resolver instanceof GovernorRequestResolver) {
                    rm.updateRequestState(requestToken, RequestState.RESOLVED);
                } else {
                    rm.overruleRequest(requestToken, portion.copy());
                }
                return sendQty;
            } else {
                req.addDelivery(portion.copy());
                return sendQty;
            }
        } catch (RuntimeException e) {
            ColonyGovernorMod.LOGGER.warn("[Colony Governor] Failed to close request {}", requestToken, e);
            return 0;
        }
    }

    private static boolean resolveMinecoloniesRequest(IColony colony, IToken<?> requestToken, ItemStack deliveredStack) {
        if (colony == null || requestToken == null || deliveredStack == null || deliveredStack.isEmpty()) {
            return false;
        }
        IRequestManager rm = colony.getRequestManager();
        if (rm == null) return false;
        try {
            IRequest<?> req = rm.getRequestForToken(requestToken);
            if (req == null) return false;
            RequestState st = req.getState();
            if (st == RequestState.COMPLETED || st == RequestState.CANCELLED
                    || st == RequestState.OVERRULED || st == RequestState.RESOLVED) {
                return true;
            }
            if (req.getRequest() instanceof IDeliverable deliv) {
                deliv.setResult(deliveredStack.copy());
            }
            req.addDelivery(deliveredStack.copy());
            if (rm.getResolverForRequest(requestToken) instanceof GovernorRequestResolver) {
                rm.updateRequestState(requestToken, RequestState.RESOLVED);
            } else {
                rm.overruleRequest(requestToken, deliveredStack.copy());
            }
            rm.markDirty();
            return true;
        } catch (RuntimeException e) {
            ColonyGovernorMod.LOGGER.warn("[Colony Governor] Failed to resolve request {}", requestToken, e);
            return false;
        }
    }

    private static void releaseRequestIfFailed(IColony colony, WorkshopTask task) {
        if (colony == null || task == null || task.requestToken == null) return;
        IRequestManager rm = colony.getRequestManager();
        if (rm == null) return;
        try {
            IRequest<?> req = rm.getRequestForToken(task.requestToken);
            if (req == null) return;
            RequestState st = req.getState();
            if (st == RequestState.COMPLETED || st == RequestState.CANCELLED
                    || st == RequestState.OVERRULED || st == RequestState.RESOLVED) {
                return;
            }
            if (rm.getResolverForRequest(task.requestToken) instanceof GovernorRequestResolver resolver) {
                rm.reassignRequest(task.requestToken, List.of(resolver.getId()));
            }
        } catch (RuntimeException ignored) {
        }
    }

    /** Traite immediatement les reconciliations alreadyDelivered + filet de securite 35s pour taches bloquees. */
    public static void tickFailSafe(IColony colony) {
        if (colony == null) return;
        long now = ColonyFacade.gameTime(colony);
        List<WorkshopTask> reconciliations = new ArrayList<>();
        WorkshopTask timedOut = null;

        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            pruneExpiredDeliveries(q, now);
            Iterator<WorkshopTask> it = q.tasks.iterator();
            while (it.hasNext()) {
                WorkshopTask t = it.next();
                if (t.alreadyDelivered) {
                    reconciliations.add(t);
                    it.remove();
                }
            }
            if (q.active != null && q.active.alreadyDelivered) {
                reconciliations.add(q.active);
                q.active = null;
            }
            if (q.active == null && !q.tasks.isEmpty()) {
                WorkshopTask head = q.tasks.peekFirst();
                if (head != null && now - head.createdTick >= FAILSAFE_TIMEOUT_TICKS) {
                    q.active = q.tasks.pollFirst();
                }
            }
            if (q.active != null && now - q.active.createdTick >= FAILSAFE_TIMEOUT_TICKS) {
                timedOut = q.active;
            }
        }
        for (WorkshopTask rec : reconciliations) {
            completeDelivery(colony, rec);
        }
        if (timedOut != null) {
            completeDelivery(colony, timedOut);
        }
    }

    public static void setLiveActivity(IColony colony, Component activity) {
        if (colony == null || activity == null) return;
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            q.liveActivity = activity;
            q.lastActivityTick = ColonyFacade.gameTime(colony);
        }
    }

    public static void setPatrolActivityIfIdle(IColony colony, Component activity) {
        if (colony == null || activity == null) return;
        ColonyQueue q = queueOf(colony);
        long now = ColonyFacade.gameTime(colony);
        synchronized (q) {
            if (q.active == null && q.tasks.isEmpty() && now - q.lastActivityTick >= 200L) {
                q.liveActivity = activity;
            }
        }
    }

    public static void setWorkshopDiagnostic(IColony colony, Component diagnostic) {
        if (colony == null) return;
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            q.workshopDiagnostic = diagnostic != null ? diagnostic : Component.empty();
        }
    }

    public static Component liveActivity(IColony colony) {
        if (colony == null) {
            return Component.translatable("com.colonygovernor.activity.idle");
        }
        ColonyQueue q = queueOf(colony);
        synchronized (q) {
            if (q.active != null && !q.active.alreadyDelivered) {
                return describeTask(q.active, true);
            }
            for (WorkshopTask t : q.tasks) {
                if (!t.alreadyDelivered) {
                    return describeTask(t, false);
                }
            }
            if (q.workshopDiagnostic != null && !q.workshopDiagnostic.getString().isBlank()) {
                return q.workshopDiagnostic;
            }
            return q.liveActivity != null ? q.liveActivity : Component.translatable("com.colonygovernor.activity.idle");
        }
    }

    private static Component describeTask(WorkshopTask t, boolean active) {
        Component itemName = !t.carriedStack.isEmpty()
                ? t.carriedStack.getHoverName()
                : (t.outputItem != null ? t.outputItem.getDescription() : Component.literal("?"));
        int qty = !t.carriedStack.isEmpty() ? t.carriedStack.getCount() : t.desiredCount;
        if (t.depositOnly) {
            return Component.translatable("com.colonygovernor.activity.crafting_hut", qty, itemName);
        }
        if (t.needsCraft && (t.phase == TaskPhase.QUEUED || t.phase == TaskPhase.WALK_TO_BENCH || t.phase == TaskPhase.CRAFTING)) {
            return Component.translatable("com.colonygovernor.activity.crafting", qty, itemName, t.targetBuildingName);
        }
        return Component.translatable(
                active ? "com.colonygovernor.activity.delivering" : "com.colonygovernor.activity.queued",
                qty, itemName, t.targetBuildingName);
    }

    public static void refundAllOnShutdown() {
        QUEUES.clear();
    }

    public static void refundColonyOnStopping(IColony colony) {
        if (colony == null) return;
        ColonyQueue q = QUEUES.remove(ColonyFacade.keyOf(colony));
        if (q == null) return;
        List<ItemStack> refunds = new ArrayList<>();
        synchronized (q) {
            if (q.active != null && !q.active.carriedStack.isEmpty()) {
                refunds.add(q.active.carriedStack);
                q.active.carriedStack = ItemStack.EMPTY;
            }
            for (WorkshopTask t : q.tasks) {
                if (!t.carriedStack.isEmpty()) {
                    refunds.add(t.carriedStack);
                    t.carriedStack = ItemStack.EMPTY;
                }
            }
        }
        for (ItemStack r : refunds) {
            GovernorTools.depositOrFallback(colony, r);
        }
    }
}
