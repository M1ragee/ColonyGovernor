package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.items.IItemHandler;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Suit les stocks agreges par categorie (bois, pierre, nourriture, metal) et estime
 * la tendance de production entre deux observations pour eviter de lancer des chantiers a vide.
 */
public final class StockTracker {

    public enum Category {
        WOOD,
        STONE,
        FOOD,
        METAL,
        OTHER
    }

    public record Snapshot(
            long tick,
            Map<Category, Integer> counts,
            Map<Category, Double> ratePerMinute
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

        if (prev != null && now > prev.tick()) {
            double minutes = (now - prev.tick()) / 1200.0;
            if (minutes >= 0.05) {
                for (Category c : Category.values()) {
                    double delta = counts.get(c) - prev.count(c);
                    rates.put(c, delta / minutes);
                }
            }
        }

        Snapshot current = new Snapshot(now, Map.copyOf(counts), Map.copyOf(rates));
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
        if (stack.isEdible()) {
            return Category.FOOD;
        }
        String path = stack.getItem().toString().toLowerCase(Locale.ROOT);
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
