package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.GovernorSavedData;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Quetes / Requisitions dynamiques du Gouverneur (v0.9.2) :
 * - Ne demande jamais un bloc de hutte verrouille par une recherche Universitaire.
 * - Validees automatiquement via l'Entrepot/Hotel de Ville ou en 1 clic "Livrer" (+15 XP Gouverneur).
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

    public static void ensureRequisition(IColony colony, String dedupKey, Item item, int amount, Component reason) {
        if (colony == null || item == null || amount <= 0) {
            return;
        }
        if (item instanceof BlockItem bi && !BlueprintArchitect.isUnlockedByResearch(colony, bi.getBlock())) {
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
        if (GovernorTools.countItem(colony, item) >= amount) {
            return;
        }

        String colKey = ColonyFacade.keyOf(colony);
        Map<String, RequisitionQuest> map = QUESTS_BY_COLONY.computeIfAbsent(colKey, k -> new LinkedHashMap<>());
        synchronized (map) {
            if (map.containsKey(dedupKey) || map.size() >= MAX_QUESTS) {
                return;
            }
            Component itemName = item.getDescription();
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
            NotificationInbox.push(colony, "quest:" + dedupKey, Component.translatable(
                    "com.colonygovernor.msg.quest_new", colony.getName(), amount, itemName, reason
            ));
        }
        GovernorSavedData.saveColonyQuests(colony);
    }

    public static void refresh(IColony colony, GovernorTools.ToolSet tools) {
        String colKey = ColonyFacade.keyOf(colony);
        Map<String, RequisitionQuest> map = QUESTS_BY_COLONY.get(colKey);
        if (map != null) {
            boolean changed = false;
            synchronized (map) {
                Iterator<Map.Entry<String, RequisitionQuest>> it = map.entrySet().iterator();
                while (it.hasNext()) {
                    RequisitionQuest q = it.next().getValue();
                    Item item = ForgeRegistries.ITEMS.getValue(q.itemId());
                    if (item == null) {
                        it.remove();
                        changed = true;
                        continue;
                    }
                    // Retire toute ancienne quete de bloc de hutte verrouille par l'Universite
                    if (q.dedupKey().startsWith("hut:") && item instanceof BlockItem bi
                            && !BlueprintArchitect.isUnlockedByResearch(colony, bi.getBlock())) {
                        it.remove();
                        changed = true;
                        continue;
                    }
                    // Retire toute quete de bloc de hutte autre que le Batisseur tant qu'aucun Batisseur L1 n'est construit
                    if (q.dedupKey().startsWith("hut:") && !"hut:builder".equals(q.dedupKey())
                            && ColonyFacade.highestBuilderLevel(colony) <= 0) {
                        it.remove();
                        changed = true;
                        continue;
                    }
                    if (GovernorTools.countItem(colony, item) >= q.amount()) {
                        it.remove();
                        changed = true;
                        ColonyFacade.rewardGovernorXp(colony, 15.0);
                        NotificationInbox.push(colony, "quest_done:" + q.id(), Component.translatable(
                                "com.colonygovernor.msg.quest_done", colony.getName(), q.amount(), q.itemName()
                        ));
                    }
                }
            }
            if (changed) {
                GovernorSavedData.saveColonyQuests(colony);
            }
        }

        // Genere des requisitions pour les outils/objets bloques sans artisan bati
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
                inv.add(leftover);
            }
        }

        synchronized (map) {
            map.remove(target.dedupKey());
        }
        GovernorSavedData.saveColonyQuests(colony);
        ColonyFacade.rewardGovernorXp(colony, 15.0);
        return Component.translatable("com.colonygovernor.gui.feedback.quest_delivered", target.amount(), target.itemName());
    }

    public static void resetAll() {
        QUESTS_BY_COLONY.clear();
    }
}
