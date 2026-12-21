package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.common.Tags;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Suit les ressources primaires directement depuis les Entrepots (IWareHouse) via les vrais tags
 * Minecraft/Forge (Bois, Pierre, Terre/Sable/Gravier, Combustible, Metal, Nourriture) ainsi que
 * le detail des principaux materiaux primaires et leur tendance par minute.
 */
public final class StockTracker {

    public enum Category {
        WOOD,
        STONE,
        EARTH,
        FUEL,
        METAL,
        FOOD,
        OTHER
    }

    public record PrimaryItemStock(
            String displayName,
            Category category,
            int count,
            double ratePerMin
    ) {
    }

    public record Snapshot(
            long tick,
            Map<Category, Integer> counts,
            Map<Category, Double> ratePerMinute,
            Map<ResourceLocation, Integer> itemCounts,
            List<PrimaryItemStock> topPrimaryItems
    ) {
        public int count(Category c) {
            return counts.getOrDefault(c, 0);
        }

        public double rate(Category c) {
            return ratePerMinute.getOrDefault(c, 0.0);
        }
    }

    private static final Map<String, Snapshot> LAST_SNAPSHOTS = new ConcurrentHashMap<>();

    private StockTracker() {
    }

    public static Snapshot sample(IColony colony) {
        long now = ColonyFacade.gameTime(colony);
        EnumMap<Category, Integer> counts = new EnumMap<>(Category.class);
        for (Category c : Category.values()) {
            counts.put(c, 0);
        }

        Map<ResourceLocation, Integer> itemCounts = new HashMap<>();
        Map<ResourceLocation, String> itemNames = new HashMap<>();
        Map<ResourceLocation, Category> itemCategories = new HashMap<>();

        List<IWareHouse> warehouses = colony.getServerBuildingManager().getWareHouses();
        if (warehouses != null) {
            for (IWareHouse wh : warehouses) {
                if (wh == null || !wh.isBuilt()) {
                    continue;
                }
                List<IItemHandler> handlers = wh.getHandlers();
                if (handlers == null) {
                    continue;
                }
                for (IItemHandler handler : handlers) {
                    if (handler == null) {
                        continue;
                    }
                    int slots = handler.getSlots();
                    for (int i = 0; i < slots; i++) {
                        ItemStack stack = handler.getStackInSlot(i);
                        if (stack.isEmpty()) {
                            continue;
                        }
                        Category cat = categorize(stack);
                        counts.put(cat, counts.get(cat) + stack.getCount());

                        if (cat != Category.OTHER) {
                            ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
                            if (id != null) {
                                itemCounts.merge(id, stack.getCount(), Integer::sum);
                                itemNames.putIfAbsent(id, stack.getHoverName().getString());
                                itemCategories.putIfAbsent(id, cat);
                            }
                        }
                    }
                }
            }
        }

        String key = ColonyFacade.keyOf(colony);
        Snapshot prev = LAST_SNAPSHOTS.get(key);
        EnumMap<Category, Double> rates = new EnumMap<>(Category.class);
        for (Category c : Category.values()) {
            rates.put(c, 0.0);
        }

        double minutes = 0.0;
        if (prev != null && now > prev.tick()) {
            minutes = (now - prev.tick()) / 1200.0;
            if (minutes >= 0.05) {
                for (Category c : Category.values()) {
                    double delta = counts.get(c) - prev.count(c);
                    rates.put(c, delta / minutes);
                }
            }
        }

        List<PrimaryItemStock> topItems = new ArrayList<>();
        for (Map.Entry<ResourceLocation, Integer> entry : itemCounts.entrySet()) {
            ResourceLocation id = entry.getKey();
            int qty = entry.getValue();
            double rate = 0.0;
            if (prev != null && minutes >= 0.05) {
                int oldQty = prev.itemCounts().getOrDefault(id, 0);
                rate = (qty - oldQty) / minutes;
            }
            topItems.add(new PrimaryItemStock(
                    itemNames.getOrDefault(id, id.getPath()),
                    itemCategories.getOrDefault(id, Category.OTHER),
                    qty,
                    rate
            ));
        }
        topItems.sort(Comparator.comparingInt(PrimaryItemStock::count).reversed());
        if (topItems.size() > 10) {
            topItems = new ArrayList<>(topItems.subList(0, 10));
        }

        Snapshot current = new Snapshot(
                now,
                Map.copyOf(counts),
                Map.copyOf(rates),
                Map.copyOf(itemCounts),
                List.copyOf(topItems)
        );
        LAST_SNAPSHOTS.put(key, current);
        return current;
    }

    public static int requiredBaselineForLevel(int targetLevel) {
        int lvl = Math.max(1, targetLevel);
        return lvl * lvl * 32;
    }

    public static boolean hasMinimumStockForBuild(IColony colony, IBuilding building, int targetLevel, GovernorProfile profile) {
        ColonyFacade.WarehouseSummary wh = ColonyFacade.inspectWarehouses(colony);
        if (wh.warehouseCount() == 0) {
            return true;
        }
        Snapshot snap = sample(colony);
        int needed = (int) Math.ceil(requiredBaselineForLevel(targetLevel) * profile.minStockCoverage());
        int wood = snap.count(Category.WOOD);
        int stone = snap.count(Category.STONE);

        String schematic = building != null ? building.getSchematicName() : "";
        if (schematic != null && schematic.toLowerCase(Locale.ROOT).contains("builder") && targetLevel <= 1) {
            return wood >= Math.max(8, needed / 4);
        }
        return wood >= needed && stone >= Math.max(8, needed / 2);
    }

    private static Category categorize(ItemStack stack) {
        if (stack.is(ItemTags.DIRT)
                || stack.is(Tags.Items.SAND)
                || stack.is(Tags.Items.GRAVEL)
                || stack.is(Items.CLAY_BALL)
                || stack.is(Items.CLAY)
                || stack.is(Items.MUD)
                || stack.is(Items.SOUL_SAND)
                || stack.is(Items.SOUL_SOIL)) {
            return Category.EARTH;
        }
        if (stack.is(ItemTags.COALS) || stack.is(Items.COAL_BLOCK) || stack.is(Items.BLAZE_ROD)) {
            return Category.FUEL;
        }
        if (stack.is(ItemTags.LOGS)
                || stack.is(ItemTags.PLANKS)
                || stack.is(Tags.Items.RODS_WOODEN)
                || stack.is(ItemTags.SAPLINGS)
                || stack.is(ItemTags.WOODEN_SLABS)
                || stack.is(ItemTags.WOODEN_STAIRS)) {
            return Category.WOOD;
        }
        if (stack.is(Tags.Items.COBBLESTONE)
                || stack.is(Tags.Items.STONE)
                || stack.is(ItemTags.STONE_CRAFTING_MATERIALS)
                || stack.is(ItemTags.STONE_BRICKS)
                || stack.is(Tags.Items.SANDSTONE)
                || stack.is(Tags.Items.NETHERRACK)) {
            return Category.STONE;
        }
        if (stack.is(Tags.Items.INGOTS)
                || stack.is(Tags.Items.RAW_MATERIALS)
                || stack.is(Tags.Items.ORES)
                || stack.is(Tags.Items.NUGGETS)
                || stack.is(Tags.Items.GEMS)) {
            return Category.METAL;
        }
        if (stack.isEdible() || stack.is(Tags.Items.CROPS) || stack.is(Tags.Items.SEEDS)) {
            return Category.FOOD;
        }

        // Repli par nom pour objets moddes sans tag Forge
        String path = stack.getItem().toString().toLowerCase(Locale.ROOT);
        if (path.contains("dirt") || path.contains("sand") || path.contains("gravel") || path.contains("clay")) {
            return Category.EARTH;
        }
        if (path.contains("coal") || path.contains("charcoal")) {
            return Category.FUEL;
        }
        if (path.contains("log") || path.contains("planks") || path.contains("wood") || path.contains("stick")) {
            return Category.WOOD;
        }
        if (path.contains("cobble") || path.contains("stone") || path.contains("andesite") || path.contains("diorite") || path.contains("granite")) {
            return Category.STONE;
        }
        if (path.contains("ingot") || path.contains("iron") || path.contains("gold") || path.contains("copper")) {
            return Category.METAL;
        }
        return Category.OTHER;
    }
}
