package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.ITownHall;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.JobGovernor;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Tuple;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.wrapper.InvWrapper;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Detecte les outils MineColonies/Structurize + Table de craft mis a disposition du Gouverneur
 * (coffres/racks HdV + Entrepots, Table de craft posee pres de l'HdV, ET inventaire personnel
 * du citoyen Gouverneur!).
 * v1.6.5 : isCleanStack() unifie, depositOrFallback() anti-perte, caches reflexion par classe, filtre JobGovernor strict.
 * v1.6.4 :
 * - Corrige l'angle mort critique : colonyStorageHandlers(), countTownHallItem() et inspect()
 *   lisent desormais aussi l'inventaire personnel du citoyen Gouverneur (sans double-comptage).
 * - depositItem() cible strictement les coffres/racks physiques (HdV puis Entrepot) et logue
 *   si le stockage est plein ; insertIntoGovernorInventory() sert de filet de secours pour les huttes craftees.
 * - consumeItem() et extractMatching() privilegient les items sains (non abimes, non enchantes)
 *   et ignorent les items propres au mod (colonygovernor:*).
 */
public final class GovernorTools {

    public record ToolSet(
            boolean hasClipboard,
            boolean hasResourceScroll,
            boolean hasBuildTool,
            boolean hasCraftingTable
    ) {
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

    private static final Map<Class<?>, Optional<Method>> INV_METHOD_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Optional<Method>> CITIZENS_METHOD_CACHE = new ConcurrentHashMap<>();

    private GovernorTools() {
    }

    public static ToolSet inspect(IColony colony) {
        boolean clipboard = false;
        boolean scroll = false;
        boolean buildTool = false;
        boolean craftingTable = false;

        for (IItemHandler handler : colonyStorageHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (stack.isEmpty()) {
                    continue;
                }
                if (stack.is(Items.CRAFTING_TABLE)) {
                    craftingTable = true;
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
                } else if (path.equals("crafting_table")) {
                    craftingTable = true;
                }
                if (clipboard && scroll && buildTool && craftingTable) {
                    return new ToolSet(true, true, true, true);
                }
            }
        }

        if (!craftingTable && hasPlacedCraftingTableInTownHall(colony)) {
            craftingTable = true;
        }
        return new ToolSet(clipboard, scroll, buildTool, craftingTable);
    }

    private static boolean isModInternalItem(Item item) {
        if (item == null) return false;
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(item);
        return id != null && ColonyGovernorMod.MODID.equals(id.getNamespace());
    }

    /** Retourne true si l'item est sain (non vide, hors items internes au mod, non abime, non enchante). */
    public static boolean isCleanStack(ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && !isModInternalItem(stack.getItem())
                && !stack.isDamaged()
                && !stack.isEnchanted();
    }

    /** Verifie si une Table de craft est posee physiquement dans ou pres de l'Hotel de Ville (rayon 12). */
    private static boolean hasPlacedCraftingTableInTownHall(IColony colony) {
        return findPlacedCraftingTablePos(colony) != null;
    }

    /** Retourne la position de la Table de craft posee pres de l'HdV, sinon celle du bloc Hotel de Ville. */
    public static BlockPos findCraftingTableOrTownHallPos(IColony colony) {
        BlockPos placed = findPlacedCraftingTablePos(colony);
        if (placed != null) {
            return placed;
        }
        if (colony != null && colony.getServerBuildingManager() != null) {
            ITownHall th = colony.getServerBuildingManager().getTownHall();
            if (th != null) {
                return th.getPosition();
            }
        }
        return null;
    }

    /** Cherche la position exacte d'un bloc Table de craft pose dans ou a proximite de l'Hotel de Ville. */
    public static BlockPos findPlacedCraftingTablePos(IColony colony) {
        if (colony == null || colony.getServerBuildingManager() == null
                || !(colony.getWorld() instanceof ServerLevel level)) {
            return null;
        }
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null || !level.isLoaded(th.getPosition())) {
            return null;
        }
        BlockPos center = th.getPosition();
        int minX = center.getX() - 12;
        int maxX = center.getX() + 12;
        int minY = Math.max(level.getMinBuildHeight(), center.getY() - 3);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, center.getY() + 6);
        int minZ = center.getZ() - 12;
        int maxZ = center.getZ() + 12;

        Tuple<BlockPos, BlockPos> corners = th.getCorners();
        if (corners != null && corners.getA() != null && corners.getB() != null
                && !BlockPos.ZERO.equals(corners.getA()) && !BlockPos.ZERO.equals(corners.getB())) {
            int cMinX = Math.min(corners.getA().getX(), corners.getB().getX()) - 2;
            int cMaxX = Math.max(corners.getA().getX(), corners.getB().getX()) + 2;
            int cMinY = Math.min(corners.getA().getY(), corners.getB().getY());
            int cMaxY = Math.max(corners.getA().getY(), corners.getB().getY());
            int cMinZ = Math.min(corners.getA().getZ(), corners.getB().getZ()) - 2;
            int cMaxZ = Math.max(corners.getA().getZ(), corners.getB().getZ()) + 2;
            if ((cMaxX - cMinX) <= 30 && (cMaxZ - cMinZ) <= 30 && (cMaxY - cMinY) <= 16) {
                minX = Math.min(minX, cMinX);
                maxX = Math.max(maxX, cMaxX);
                minY = Math.max(level.getMinBuildHeight(), Math.min(minY, cMinY));
                maxY = Math.min(level.getMaxBuildHeight() - 1, Math.max(maxY, cMaxY));
                minZ = Math.min(minZ, cMinZ);
                maxZ = Math.max(maxZ, cMaxZ);
            }
        }

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                cursor.set(x, minY, z);
                if (!level.isLoaded(cursor)) {
                    continue;
                }
                for (int y = minY; y <= maxY; y++) {
                    cursor.set(x, y, z);
                    if (level.getBlockState(cursor).is(Blocks.CRAFTING_TABLE)) {
                        return cursor.immutable();
                    }
                }
            }
        }
        return null;
    }

    /** Retourne l'inventaire personnel du ou des citoyens Gouverneurs (et assignes a l'HdV). */
    public static List<IItemHandler> governorCitizenHandlers(IColony colony) {
        List<IItemHandler> out = new ArrayList<>();
        if (colony == null || colony.getServerBuildingManager() == null) {
            return out;
        }
        Set<Integer> seenCitizenIds = new HashSet<>();
        Set<Object> seenRawInv = Collections.newSetFromMap(new IdentityHashMap<>());

        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th != null) {
            try {
                for (ICitizenData cd : th.getAllAssignedCitizen()) {
                    if (cd != null && cd.getJob() instanceof JobGovernor && seenCitizenIds.add(cd.getId())) {
                        IItemHandler h = unwrapCitizenInventory(cd, seenRawInv);
                        if (h != null) out.add(h);
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }

        if (colony.getCitizenManager() != null) {
            for (ICitizenData cd : listAllCitizensSafely(colony)) {
                if (cd == null || !seenCitizenIds.add(cd.getId())) continue;
                try {
                    if (cd.getJob() instanceof JobGovernor) {
                        IItemHandler h = unwrapCitizenInventory(cd, seenRawInv);
                        if (h != null) out.add(h);
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }
        return out;
    }

    private static Collection<ICitizenData> listAllCitizensSafely(IColony colony) {
        Object mgr = colony.getCitizenManager();
        if (mgr == null) return List.of();
        Method m = CITIZENS_METHOD_CACHE.computeIfAbsent(mgr.getClass(), cls -> {
            try {
                return Optional.of(cls.getMethod("getCitizens"));
            } catch (NoSuchMethodException e) {
                return Optional.empty();
            }
        }).orElse(null);
        if (m == null) return List.of();
        try {
            Object raw = m.invoke(mgr);
            if (raw instanceof Collection<?> col) {
                List<ICitizenData> out = new ArrayList<>(col.size());
                for (Object o : col) {
                    if (o instanceof ICitizenData cd) out.add(cd);
                }
                return out;
            }
        } catch (Exception ignored) {
        }
        return List.of();
    }

    private static IItemHandler unwrapCitizenInventory(ICitizenData cd, Set<Object> seenRawInv) {
        if (cd == null) return null;
        Method m = INV_METHOD_CACHE.computeIfAbsent(cd.getClass(), cls -> {
            try {
                return Optional.of(ICitizenData.class.getMethod("getInventory"));
            } catch (NoSuchMethodException e) {
                try {
                    return Optional.of(cls.getMethod("getInventory"));
                } catch (NoSuchMethodException ignored) {
                    return Optional.empty();
                }
            }
        }).orElse(null);
        if (m == null) return null;
        try {
            Object inv = m.invoke(cd);
            if (inv == null || !seenRawInv.add(inv)) {
                return null;
            }
            if (inv instanceof IItemHandler ih) {
                return ih;
            }
            if (inv instanceof Container container) {
                return new InvWrapper(container);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Collecte uniquement les inventaires physiques d'un batiment (bloc de hutte + racks/coffres),
     * dedupliques par BlockPos afin d'eviter tout double-comptage.
     */
    public static List<IItemHandler> physicalBuildingHandlers(IColony colony, IBuilding building) {
        List<IItemHandler> out = new ArrayList<>();
        if (building == null) {
            return out;
        }
        Set<BlockPos> seenPos = new HashSet<>();
        Set<IItemHandler> seenHandlers = Collections.newSetFromMap(new IdentityHashMap<>());

        try {
            BlockPos hutPos = building.getPosition();
            if (hutPos != null) {
                seenPos.add(hutPos);
            }
            BlockEntity hutTe = building.getTileEntity();
            if (hutTe != null) {
                hutTe.getCapability(ForgeCapabilities.ITEM_HANDLER).ifPresent(h -> {
                    if (seenHandlers.add(h)) out.add(h);
                });
            }
        } catch (RuntimeException ignored) {
        }

        if (colony != null && colony.getWorld() instanceof ServerLevel level) {
            try {
                List<BlockPos> containers = building.getContainers();
                if (containers != null) {
                    for (BlockPos pos : containers) {
                        if (pos == null || !seenPos.add(pos) || !level.isLoaded(pos)) continue;
                        BlockEntity be = level.getBlockEntity(pos);
                        if (be != null) {
                            be.getCapability(ForgeCapabilities.ITEM_HANDLER).ifPresent(h -> {
                                if (seenHandlers.add(h)) out.add(h);
                            });
                        }
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        return out;
    }

    /**
     * Collecte tous les IItemHandler d'un batiment :
     * coffre de hutte + racks (dedupliques), puis handlers natifs MineColonies (poches des citoyens assignes).
     */
    public static List<IItemHandler> buildingHandlers(IColony colony, IBuilding building) {
        List<IItemHandler> out = new ArrayList<>(physicalBuildingHandlers(colony, building));
        if (building == null) {
            return out;
        }
        Set<IItemHandler> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.addAll(out);

        try {
            List<IItemHandler> nativeHandlers = building.getHandlers();
            if (nativeHandlers != null) {
                for (IItemHandler h : nativeHandlers) {
                    if (h != null && seen.add(h)) {
                        out.add(h);
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    /** Compte un item stocke physiquement dans le coffre de hutte / racks d'un batiment (zero double-comptage). */
    public static int countPhysicalItemInBuilding(IColony colony, IBuilding building, Item item) {
        if (building == null || item == null) {
            return 0;
        }
        List<IItemHandler> handlers = physicalBuildingHandlers(colony, building);
        if (handlers.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (IItemHandler handler : handlers) {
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

    /** Coffres et racks physiques centraux uniquement (HdV + Entrepots batis) — utilise pour les depots. */
    public static List<IItemHandler> physicalStorageHandlers(IColony colony) {
        List<IItemHandler> out = new ArrayList<>();
        if (colony == null || colony.getServerBuildingManager() == null) {
            return out;
        }
        Set<IItemHandler> seen = Collections.newSetFromMap(new IdentityHashMap<>());

        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th != null) {
            for (IItemHandler h : physicalBuildingHandlers(colony, th)) {
                if (seen.add(h)) out.add(h);
            }
        }
        List<IWareHouse> warehouses = colony.getServerBuildingManager().getWareHouses();
        if (warehouses != null) {
            for (IWareHouse wh : warehouses) {
                if (wh == null || !wh.isBuilt()) {
                    continue;
                }
                for (IItemHandler h : physicalBuildingHandlers(colony, wh)) {
                    if (seen.add(h)) out.add(h);
                }
            }
        }
        return out;
    }

    /**
     * Retourne tous les inventaires centraux lisibles par le Gouverneur :
     * 1. Coffre/racks de l'Hotel de Ville
     * 2. Coffres/racks des Entrepots batis
     * 3. Inventaire personnel du citoyen Gouverneur (bloc/outil donne directement au PNJ!)
     */
    public static List<IItemHandler> colonyStorageHandlers(IColony colony) {
        List<IItemHandler> out = new ArrayList<>(physicalStorageHandlers(colony));
        if (colony == null) {
            return out;
        }
        Set<IItemHandler> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.addAll(out);

        for (IItemHandler h : governorCitizenHandlers(colony)) {
            if (seen.add(h)) {
                out.add(h);
            }
        }
        return out;
    }

    /** Retourne un instantane des quantites d'items sains (non enchantes, non abimes) en stock central + Gouverneur. */
    public static Map<Item, Integer> storageSnapshot(IColony colony) {
        Map<Item, Integer> map = new LinkedHashMap<>();
        for (IItemHandler handler : colonyStorageHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (!isCleanStack(stack)) {
                    continue;
                }
                map.merge(stack.getItem(), stack.getCount(), Integer::sum);
            }
        }
        return map;
    }

    /** Compte les exemplaires sains (non abimes, non enchantes, hors items internes au mod). */
    public static int countItem(IColony colony, Item item) {
        return countCleanItem(colony, item);
    }

    public static int countCleanItem(IColony colony, Item item) {
        if (item == null || isModInternalItem(item)) {
            return 0;
        }
        int total = 0;
        for (IItemHandler handler : colonyStorageHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (isCleanStack(stack) && stack.is(item)) {
                    total += stack.getCount();
                }
            }
        }
        return total;
    }

    /** Compte les items sains correspondant au predicat. */
    public static int countMatching(IColony colony, Predicate<ItemStack> matcher) {
        return countCleanMatching(colony, matcher);
    }

    public static int countCleanMatching(IColony colony, Predicate<ItemStack> matcher) {
        if (matcher == null) {
            return 0;
        }
        int total = 0;
        for (IItemHandler handler : colonyStorageHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (isCleanStack(stack) && matcher.test(stack)) {
                    total += stack.getCount();
                }
            }
        }
        return total;
    }

    /**
     * Compte les items sains correspondant au predicat apres deduction des items et outils
     * deja reserves par les taches en file d'attente de GovernorWorkshopQueue.
     */
    public static int countUnreservedCleanMatching(
            IColony colony,
            Predicate<ItemStack> matcher,
            Map<Item, Integer> reservedItems,
            List<Predicate<ItemStack>> reservedMatchers
    ) {
        if (matcher == null) {
            return 0;
        }
        Map<Item, Integer> availableByItem = new LinkedHashMap<>();
        for (IItemHandler handler : colonyStorageHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (isCleanStack(stack) && matcher.test(stack)) {
                    availableByItem.merge(stack.getItem(), stack.getCount(), Integer::sum);
                }
            }
        }
        if (availableByItem.isEmpty()) {
            return 0;
        }
        if (reservedItems != null && !reservedItems.isEmpty()) {
            for (Map.Entry<Item, Integer> e : new ArrayList<>(availableByItem.entrySet())) {
                int res = reservedItems.getOrDefault(e.getKey(), 0);
                if (res > 0) {
                    int left = Math.max(0, e.getValue() - res);
                    if (left > 0) availableByItem.put(e.getKey(), left);
                    else availableByItem.remove(e.getKey());
                }
            }
        }
        if (reservedMatchers != null && !reservedMatchers.isEmpty() && !availableByItem.isEmpty()) {
            for (Predicate<ItemStack> rm : reservedMatchers) {
                if (rm == null) continue;
                for (Map.Entry<Item, Integer> e : new ArrayList<>(availableByItem.entrySet())) {
                    if (e.getValue() > 0 && rm.test(new ItemStack(e.getKey(), 1))) {
                        int left = e.getValue() - 1;
                        if (left > 0) availableByItem.put(e.getKey(), left);
                        else availableByItem.remove(e.getKey());
                        break;
                    }
                }
            }
        }
        int total = 0;
        for (int c : availableByItem.values()) {
            total += c;
        }
        return total;
    }

    /** Consomme proprement une quantite exacte d'items sains (meme invariant que countItem + rollback anti-perte). */
    public static boolean consumeItem(IColony colony, Item item, int amount) {
        if (item == null || amount <= 0 || isModInternalItem(item)) {
            return false;
        }
        if (countCleanItem(colony, item) < amount) {
            return false;
        }
        int remaining = amount;
        List<ItemStack> taken = new ArrayList<>();
        for (IItemHandler handler : colonyStorageHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots && remaining > 0; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (isCleanStack(stack) && stack.is(item)) {
                    ItemStack extracted = handler.extractItem(i, remaining, false);
                    if (!extracted.isEmpty()) {
                        taken.add(extracted);
                        remaining -= extracted.getCount();
                    }
                }
            }
        }
        if (remaining > 0) {
            for (ItemStack back : taken) {
                depositOrFallback(colony, back);
            }
            return false;
        }
        return true;
    }

    /** Extrait jusqu'a maxAmount items sains correspondant au predicat. */
    public static List<ItemStack> extractMatching(IColony colony, Predicate<ItemStack> matcher, int maxAmount) {
        List<ItemStack> extractedList = new ArrayList<>();
        if (matcher == null || maxAmount <= 0) {
            return extractedList;
        }
        int remaining = maxAmount;
        for (IItemHandler handler : colonyStorageHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots && remaining > 0; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (isCleanStack(stack) && matcher.test(stack)) {
                    ItemStack pulled = handler.extractItem(i, remaining, false);
                    if (!pulled.isEmpty()) {
                        extractedList.add(pulled);
                        remaining -= pulled.getCount();
                    }
                }
            }
        }
        return extractedList;
    }

    /** Depose un ItemStack dans l'Hotel de Ville ou l'Entrepot (coffres/racks physiques) ; retourne le reste. */
    public static ItemStack depositItem(IColony colony, ItemStack toInsert) {
        return depositItemInternal(colony, toInsert, true);
    }

    private static ItemStack depositItemInternal(IColony colony, ItemStack toInsert, boolean warnIfFull) {
        if (toInsert == null || toInsert.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack remaining = toInsert.copy();
        for (IItemHandler handler : physicalStorageHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots && !remaining.isEmpty(); i++) {
                remaining = handler.insertItem(i, remaining, false);
            }
            if (remaining.isEmpty()) {
                return ItemStack.EMPTY;
            }
        }
        if (warnIfFull && !remaining.isEmpty()) {
            ColonyGovernorMod.LOGGER.warn("[Colony Governor] Central storage full in '{}': {}x {} could not be deposited.",
                    colony != null ? colony.getName() : "?", remaining.getCount(), remaining.getItem());
        }
        return remaining;
    }

    /**
     * Depot anti-perte :
     * 1. Coffres/racks physiques centraux (HdV puis Entrepots batis).
     * 2. Inventaire personnel du citoyen Gouverneur.
     * 3. Drop au sol a l'Hotel de Ville (si chunk charge) afin qu'aucun item ne disparaisse.
     * Retourne ItemStack.EMPTY sauf si le chunk est decharge et tous les inventaires pleins.
     */
    public static ItemStack depositOrFallback(IColony colony, ItemStack toInsert) {
        if (toInsert == null || toInsert.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack remaining = depositItemInternal(colony, toInsert, false);
        if (remaining.isEmpty()) {
            return ItemStack.EMPTY;
        }
        remaining = insertIntoGovernorInventory(colony, remaining);
        if (remaining.isEmpty()) {
            return ItemStack.EMPTY;
        }
        if (colony != null && colony.getWorld() instanceof ServerLevel level && colony.getServerBuildingManager() != null) {
            ITownHall th = colony.getServerBuildingManager().getTownHall();
            if (th != null && th.getPosition() != null && level.isLoaded(th.getPosition())) {
                BlockPos pos = th.getPosition();
                ItemEntity drop = new ItemEntity(level, pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5, remaining.copy());
                drop.setDefaultPickUpDelay();
                if (level.addFreshEntity(drop)) {
                    ColonyGovernorMod.LOGGER.warn(
                            "[Colony Governor] Storage & Governor inventory full in '{}': dropped {}x {} at Town Hall {}.",
                            colony.getName(), remaining.getCount(), remaining.getItem(), pos.toShortString());
                    return ItemStack.EMPTY;
                }
            }
        }
        ColonyGovernorMod.LOGGER.error(
                "[Colony Governor] Storage, Governor inventory full and Town Hall unloaded in '{}': {}x {} could not be placed!",
                colony != null ? colony.getName() : "?", remaining.getCount(), remaining.getItem());
        return remaining;
    }

    /** Filet de secours : depose dans l'inventaire du citoyen Gouverneur si tous les coffres centraux sont pleins. */
    public static ItemStack insertIntoGovernorInventory(IColony colony, ItemStack toInsert) {
        if (toInsert == null || toInsert.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack remaining = toInsert.copy();
        for (IItemHandler handler : governorCitizenHandlers(colony)) {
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

    /** Insere un ItemStack dans les coffres/racks d'un batiment (hutte d'abord), puis handlers natifs si plein. */
    public static ItemStack insertIntoBuilding(IColony colony, IBuilding building, ItemStack toInsert) {
        if (building == null || toInsert == null || toInsert.isEmpty()) {
            return toInsert != null ? toInsert : ItemStack.EMPTY;
        }
        ItemStack remaining = toInsert.copy();
        for (IItemHandler handler : physicalBuildingHandlers(colony, building)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots && !remaining.isEmpty(); i++) {
                remaining = handler.insertItem(i, remaining, false);
            }
            if (remaining.isEmpty()) {
                return ItemStack.EMPTY;
            }
        }
        if (!remaining.isEmpty()) {
            for (IItemHandler handler : buildingHandlers(colony, building)) {
                int slots = handler.getSlots();
                for (int i = 0; i < slots && !remaining.isEmpty(); i++) {
                    remaining = handler.insertItem(i, remaining, false);
                }
                if (remaining.isEmpty()) {
                    return ItemStack.EMPTY;
                }
            }
        }
        return remaining;
    }

    public static ItemStack insertIntoBuilding(IBuilding building, ItemStack toInsert) {
        return insertIntoBuilding(building != null ? building.getColony() : null, building, toInsert);
    }

    /** Verifie si le batiment a au moins un slot libre (ou empilable) pour recevoir cet item. */
    public static boolean canAcceptItem(IColony colony, IBuilding building, ItemStack probe) {
        if (building == null || probe == null || probe.isEmpty()) {
            return false;
        }
        ItemStack one = probe.copy();
        one.setCount(1);
        for (IItemHandler handler : buildingHandlers(colony, building)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots; i++) {
                ItemStack rem = handler.insertItem(i, one, true);
                if (rem.isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean canAcceptItem(IBuilding building, ItemStack probe) {
        return canAcceptItem(building != null ? building.getColony() : null, building, probe);
    }

    /** Compte un item sain stocke dans l'Hotel de Ville (coffre + racks + poches du Gouverneur). */
    public static int countTownHallItem(IColony colony, Item item) {
        if (colony == null || item == null || isModInternalItem(item) || colony.getServerBuildingManager() == null) {
            return 0;
        }
        int total = 0;
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th != null) {
            for (IItemHandler handler : physicalBuildingHandlers(colony, th)) {
                int slots = handler.getSlots();
                for (int i = 0; i < slots; i++) {
                    ItemStack stack = handler.getStackInSlot(i);
                    if (isCleanStack(stack) && stack.is(item)) {
                        total += stack.getCount();
                    }
                }
            }
        }
        for (IItemHandler handler : governorCitizenHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (isCleanStack(stack) && stack.is(item)) {
                    total += stack.getCount();
                }
            }
        }
        return total;
    }

    /** Compte les items sains correspondant a un predicat dans l'Hotel de Ville + poches du Gouverneur. */
    public static int countTownHallMatching(IColony colony, Predicate<ItemStack> matcher) {
        if (colony == null || matcher == null || colony.getServerBuildingManager() == null) {
            return 0;
        }
        int total = 0;
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th != null) {
            for (IItemHandler handler : physicalBuildingHandlers(colony, th)) {
                int slots = handler.getSlots();
                for (int i = 0; i < slots; i++) {
                    ItemStack stack = handler.getStackInSlot(i);
                    if (isCleanStack(stack) && matcher.test(stack)) {
                        total += stack.getCount();
                    }
                }
            }
        }
        for (IItemHandler handler : governorCitizenHandlers(colony)) {
            int slots = handler.getSlots();
            for (int i = 0; i < slots; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (isCleanStack(stack) && matcher.test(stack)) {
                    total += stack.getCount();
                }
            }
        }
        return total;
    }
}
