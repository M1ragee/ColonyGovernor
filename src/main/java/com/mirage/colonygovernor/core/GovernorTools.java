package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.workerbuildings.ITownHall;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Detecte les outils MineColonies/Structurize mis a disposition du Gouverneur
 * (dans l'Hotel de Ville ou l'Entrepot) et fournit des helpers survie de comptage/retrait/depot.
 *
 * Les outils ne sont jamais bloquants : ils facilitent et etendent les capacites du Gouverneur.
 */
public final class GovernorTools {

    public record ToolSet(boolean hasClipboard, boolean hasResourceScroll, boolean hasBuildTool) {
        public int maxBlockedScan() {
            return hasClipboard ? 40 : 8;
        }

        public int maxPlacementRadius() {
            return hasBuildTool ? 64 : 36;
        }

        public int placementStep() {
            return hasBuildTool ? 2 : 4;
        }
    }

    private GovernorTools() {
    }

    public static ToolSet inspect(IColony colony) {
        boolean clipboard = false;
        boolean scroll = false;
        boolean buildTool = false;

        for (IItemHandler handler : colonyStorageHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (stack.isEmpty()) {
                    continue;
                }
                ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
                if (id == null) {
                    continue;
                }
                String path = id.getPath().toLowerCase(Locale.ROOT);
                if (path.contains("clipboard")) {
                    clipboard = true;
                } else if (path.contains("resourcescroll")) {
                    scroll = true;
                } else if (path.contains("sceptergold") || path.contains("buildtool")) {
                    buildTool = true;
                }
                if (clipboard && scroll && buildTool) {
                    return new ToolSet(true, true, true);
                }
            }
        }
        return new ToolSet(clipboard, scroll, buildTool);
    }

    /** Retourne tous les inventaires accessibles de la colonie (Entrepots batis + Hotel de Ville). */
    public static List<IItemHandler> colonyStorageHandlers(IColony colony) {
        List<IItemHandler> out = new ArrayList<>();
        if (colony == null || colony.getServerBuildingManager() == null) {
            return out;
        }
        List<IWareHouse> warehouses = colony.getServerBuildingManager().getWareHouses();
        if (warehouses != null) {
            for (IWareHouse wh : warehouses) {
                if (wh == null || !wh.isBuilt()) {
                    continue;
                }
                List<IItemHandler> handlers = wh.getHandlers();
                if (handlers != null) {
                    for (IItemHandler h : handlers) {
                        if (h != null) out.add(h);
                    }
                }
            }
        }
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th != null) {
            List<IItemHandler> handlers = th.getHandlers();
            if (handlers != null) {
                for (IItemHandler h : handlers) {
                    if (h != null) out.add(h);
                }
            }
        }
        return out;
    }

    public static int countItem(IColony colony, Item item) {
        if (item == null) {
            return 0;
        }
        int total = 0;
        for (IItemHandler handler : colonyStorageHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (!stack.isEmpty() && stack.is(item)) {
                    total += stack.getCount();
                }
            }
        }
        return total;
    }

    /** Consomme proprement une quantite exacte dans l'Entrepot/Hotel de Ville (verifie d'abord). */
    public static boolean consumeItem(IColony colony, Item item, int amount) {
        if (item == null || amount <= 0) {
            return false;
        }
        if (countItem(colony, item) < amount) {
            return false;
        }
        int remaining = amount;
        for (IItemHandler handler : colonyStorageHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots && remaining > 0; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (!stack.isEmpty() && stack.is(item)) {
                    ItemStack extracted = handler.extractItem(i, remaining, false);
                    remaining -= extracted.getCount();
                }
            }
            if (remaining <= 0) {
                return true;
            }
        }
        return remaining <= 0;
    }

    /** Depose un ItemStack dans l'Entrepot ou l'Hotel de Ville ; retourne le reste non insere. */
    public static ItemStack depositItem(IColony colony, ItemStack toInsert) {
        ItemStack remaining = toInsert.copy();
        for (IItemHandler handler : colonyStorageHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots && !remaining.isEmpty(); i++) {
                remaining = handler.insertItem(i, remaining, false);
            }
            if (remaining.isEmpty()) {
                return ItemStack.EMPTY;
            }
        }
        return remaining;
    }
}
