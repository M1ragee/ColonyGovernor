package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.GovernorManager;
import com.mirage.colonygovernor.GovernorSavedData;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Quetes / Requisitions dynamiques du Gouverneur (v1.6.5) :
 * - visibleQuests() purement en lecture seule pour StateResponsePacket (zero XP/save/chat/craft a l'ouverture du GUI).
 * - Aucun verrou imbrique : toutes les notifications, saves et planifications de craft sont executees hors synchronized(map).
 * - Utilise GovernorTools.countCleanItem() pour ne jamais valider une quete d'outil avec un item abime/enchante.
 */
public final class GovernorQuestManager {

    public record RequisitionQuest(
            int id,
            String dedupKey,
            ResourceLocation itemId,
            int amount,
            Component itemName,
            Component reason,
            long createdTick
    ) {
    }

    private static final int MAX_QUESTS = 8;
    private static final AtomicInteger NEXT_ID = new AtomicInteger(1);
    private static final Map<String, Map<String, RequisitionQuest>> QUESTS_BY_COLONY = new ConcurrentHashMap<>();

    private GovernorQuestManager() {
    }

    public static void restoreQuests(IColony colony, List<RequisitionQuest> restored) {
        if (colony == null || restored == null || restored.isEmpty()) {
            return;
        }
        String colKey = ColonyFacade.keyOf(colony);
        Map<String, RequisitionQuest> map = QUESTS_BY_COLONY.computeIfAbsent(colKey, k -> new LinkedHashMap<>());
        int maxId = NEXT_ID.get();
        synchronized (map) {
            for (RequisitionQuest q : restored) {
                map.putIfAbsent(q.dedupKey(), q);
                maxId = Math.max(maxId, q.id() + 1);
            }
        }
        final int nextFloor = maxId;
        NEXT_ID.updateAndGet(cur -> Math.max(cur, nextFloor));
    }

    public static List<RequisitionQuest> activeQuests(IColony colony) {
        Map<String, RequisitionQuest> map = QUESTS_BY_COLONY.get(ColonyFacade.keyOf(colony));
        if (map == null || map.isEmpty()) {
            return List.of();
        }
        synchronized (map) {
            return List.copyOf(map.values());
        }
    }

    /**
     * Lecture seule pour la synchronisation reseau GUI : masque instantanement toute quete deja
     * satisfaite (y compris depuis l'inventaire du Gouverneur) sans effet de bord (pas d'XP, save ou chat).
     */
    public static List<RequisitionQuest> visibleQuests(IColony colony) {
        List<RequisitionQuest> snapshot = activeQuests(colony);
        if (snapshot.isEmpty() || colony == null) {
            return snapshot;
        }
        boolean underRaid = RaidCrisisManager.isUnderRaid(colony);
        boolean hasActiveResearch = UniversityResearchAdvisor.hasActiveResearch(colony);
        int maxBuilderLvl = ColonyFacade.highestBuilderLevel(colony);

        List<RequisitionQuest> visible = new ArrayList<>(snapshot.size());
        for (RequisitionQuest q : snapshot) {
            Item item = ForgeRegistries.ITEMS.getValue(q.itemId());
            if (item == null) continue;
            if (q.dedupKey().startsWith("raid_supply:") && !underRaid) continue;
            if (q.dedupKey().startsWith("research:") && hasActiveResearch) continue;
            if (q.dedupKey().startsWith("farm_field:")) {
                try {
                    long farmPos = Long.parseLong(q.dedupKey().substring("farm_field:".length()));
                    if (FarmerFieldMonitor.isFarmFieldQuestSatisfied(colony, farmPos)) continue;
                } catch (NumberFormatException ignored) {
                }
            }
            if (q.dedupKey().startsWith("hut:") && item instanceof BlockItem bi
                    && !BlueprintArchitect.isUnlockedByResearch(colony, bi.getBlock())) {
                continue;
            }
            if (q.dedupKey().startsWith("hut:") && !"hut:builder".equals(q.dedupKey()) && maxBuilderLvl <= 0) {
                continue;
            }
            if (GovernorTools.countCleanItem(colony, item) >= q.amount()) {
                continue;
            }
            visible.add(q);
        }
        return visible;
    }

    public static void ensureRequisition(IColony colony, String dedupKey, Item item, int amount, Component reason) {
        if (colony == null || item == null || amount <= 0) {
            return;
        }
        if (dedupKey.startsWith("hut:") && item instanceof BlockItem bi
                && !BlueprintArchitect.isUnlockedByResearch(colony, bi.getBlock())) {
            return;
        }
        if (dedupKey.startsWith("hut:") && !"hut:builder".equals(dedupKey)
                && ColonyFacade.highestBuilderLevel(colony) <= 0) {
            return;
        }
        ResourceLocation itemId = ForgeRegistries.ITEMS.getKey(item);
        if (itemId == null) {
            return;
        }
        if (GovernorTools.countCleanItem(colony, item) >= amount) {
            return;
        }
        if (dedupKey.startsWith("hut:") && GovernorManager.getLevel(colony) == AutonomyLevel.AUTO) {
            if (StarterWorkshopPolicy.tryScheduleHutCraft(colony, item)) {
                return;
            }
        }

        String colKey = ColonyFacade.keyOf(colony);
        Map<String, RequisitionQuest> map = QUESTS_BY_COLONY.computeIfAbsent(colKey, k -> new LinkedHashMap<>());
        Component itemName = item.getDescription();
        boolean added = false;
        synchronized (map) {
            if (!map.containsKey(dedupKey) && map.size() < MAX_QUESTS) {
                RequisitionQuest q = new RequisitionQuest(
                        NEXT_ID.getAndIncrement(),
                        dedupKey,
                        itemId,
                        amount,
                        itemName,
                        reason,
                        ColonyFacade.gameTime(colony)
                );
                map.put(dedupKey, q);
                added = true;
            }
        }
        if (added) {
            NotificationInbox.push(colony, "quest:" + dedupKey, Component.translatable(
                    "com.colonygovernor.msg.quest_new", colony.getName(), amount, itemName, reason
            ));
            GovernorSavedData.saveColonyQuests(colony);
        }
    }

    public static void refresh(IColony colony, GovernorTools.ToolSet tools) {
        String colKey = ColonyFacade.keyOf(colony);
        Map<String, RequisitionQuest> map = QUESTS_BY_COLONY.get(colKey);
        boolean underRaid = RaidCrisisManager.isUnderRaid(colony);
        boolean hasActiveResearch = UniversityResearchAdvisor.hasActiveResearch(colony);
        boolean isAuto = GovernorManager.getLevel(colony) == AutonomyLevel.AUTO;
        int maxBuilderLvl = ColonyFacade.highestBuilderLevel(colony);

        if (map != null) {
            List<RequisitionQuest> snapshot;
            synchronized (map) {
                snapshot = List.copyOf(map.values());
            }

            List<RequisitionQuest> toRemoveObsolete = new ArrayList<>();
            List<RequisitionQuest> toComplete = new ArrayList<>();
            List<RequisitionQuest> toTakeOverCraft = new ArrayList<>();

            for (RequisitionQuest q : snapshot) {
                Item item = ForgeRegistries.ITEMS.getValue(q.itemId());
                if (item == null) {
                    toRemoveObsolete.add(q);
                    continue;
                }
                if (q.dedupKey().startsWith("raid_supply:") && !underRaid) {
                    toRemoveObsolete.add(q);
                    continue;
                }
                if (q.dedupKey().startsWith("research:") && hasActiveResearch) {
                    toRemoveObsolete.add(q);
                    continue;
                }
                if (q.dedupKey().startsWith("farm_field:")) {
                    try {
                        long farmPos = Long.parseLong(q.dedupKey().substring("farm_field:".length()));
                        if (FarmerFieldMonitor.isFarmFieldQuestSatisfied(colony, farmPos)) {
                            toRemoveObsolete.add(q);
                            continue;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
                if (q.dedupKey().startsWith("hut:") && item instanceof BlockItem bi
                        && !BlueprintArchitect.isUnlockedByResearch(colony, bi.getBlock())) {
                    toRemoveObsolete.add(q);
                    continue;
                }
                if (q.dedupKey().startsWith("hut:") && !"hut:builder".equals(q.dedupKey()) && maxBuilderLvl <= 0) {
                    toRemoveObsolete.add(q);
                    continue;
                }
                if (GovernorTools.countCleanItem(colony, item) >= q.amount()) {
                    toComplete.add(q);
                    continue;
                }
                if (q.dedupKey().startsWith("hut:") && isAuto && tools.hasCraftingTable()) {
                    if (StarterWorkshopPolicy.tryScheduleHutCraft(colony, item)) {
                        toTakeOverCraft.add(q);
                    }
                }
            }

            boolean changed = false;
            List<RequisitionQuest> actuallyCompleted = new ArrayList<>();
            synchronized (map) {
                for (RequisitionQuest q : toRemoveObsolete) {
                    if (map.remove(q.dedupKey(), q)) changed = true;
                }
                for (RequisitionQuest q : toTakeOverCraft) {
                    if (map.remove(q.dedupKey(), q)) changed = true;
                }
                for (RequisitionQuest q : toComplete) {
                    if (map.remove(q.dedupKey(), q)) {
                        changed = true;
                        actuallyCompleted.add(q);
                    }
                }
            }
            for (RequisitionQuest q : actuallyCompleted) {
                ColonyFacade.rewardGovernorXp(colony, 15.0);
                NotificationInbox.push(colony, "quest_done:" + q.id(), Component.translatable(
                        "com.colonygovernor.msg.quest_done", colony.getName(), q.amount(), q.itemName()
                ));
            }
            if (changed) {
                GovernorSavedData.saveColonyQuests(colony);
            }
        }

        for (ProductionChainAnalyzer.ChainRecommendation rec : ProductionChainAnalyzer.analyze(colony, tools)) {
            if (rec.resolvedItem() != null) {
                var artisanSpec = BlueprintArchitect.specForKey(rec.missingArtisanKey());
                Component artisanName = (artisanSpec != null && artisanSpec.resolveBlock() != null)
                        ? artisanSpec.resolveBlock().getName()
                        : Component.literal(rec.missingArtisanKey());
                String reasonKey = rec.lockedByResearch()
                        ? "com.colonygovernor.quest.reason.worker_blocker_locked"
                        : "com.colonygovernor.quest.reason.worker_blocker";
                ensureRequisition(
                        colony,
                        "blocker:" + ForgeRegistries.ITEMS.getKey(rec.resolvedItem()),
                        rec.resolvedItem(),
                        1,
                        Component.translatable(reasonKey, rec.requestingBuilding(), artisanName)
                );
            }
        }
    }

    public static Component deliverFromPlayer(IColony colony, ServerPlayer player, int questId) {
        String colKey = ColonyFacade.keyOf(colony);
        Map<String, RequisitionQuest> map = QUESTS_BY_COLONY.get(colKey);
        if (map == null) {
            return Component.translatable("com.colonygovernor.gui.feedback.quest_not_found");
        }

        RequisitionQuest target = null;
        synchronized (map) {
            for (RequisitionQuest q : map.values()) {
                if (q.id() == questId) {
                    target = q;
                    break;
                }
            }
        }
        if (target == null) {
            return Component.translatable("com.colonygovernor.gui.feedback.quest_not_found");
        }

        Item item = ForgeRegistries.ITEMS.getValue(target.itemId());
        if (item == null) {
            return Component.translatable("com.colonygovernor.gui.feedback.quest_not_found");
        }

        int have = 0;
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item)) {
                have += st.getCount();
            }
        }
        if (have < target.amount()) {
            return Component.translatable("com.colonygovernor.gui.feedback.quest_missing_item", target.amount(), target.itemName());
        }

        int toTake = target.amount();
        List<ItemStack> taken = new ArrayList<>();
        for (int i = 0; i < inv.getContainerSize() && toTake > 0; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item)) {
                int take = Math.min(toTake, st.getCount());
                taken.add(st.split(take));
                toTake -= take;
            }
        }
        inv.setChanged();

        for (ItemStack st : taken) {
            ItemStack leftover = GovernorTools.depositItem(colony, st);
            if (!leftover.isEmpty()) {
                leftover = GovernorTools.insertIntoGovernorInventory(colony, leftover);
            }
            if (!leftover.isEmpty()) {
                inv.add(leftover);
            }
        }

        synchronized (map) {
            map.remove(target.dedupKey(), target);
        }
        GovernorSavedData.saveColonyQuests(colony);
        ColonyFacade.rewardGovernorXp(colony, 15.0);
        return Component.translatable("com.colonygovernor.gui.feedback.quest_delivered", target.amount(), target.itemName());
    }

    public static void resetAll() {
        QUESTS_BY_COLONY.clear();
    }
}
