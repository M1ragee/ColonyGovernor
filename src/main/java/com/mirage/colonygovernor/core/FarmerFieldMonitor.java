package com.mirage.colonygovernor.core;

import com.minecolonies.api.blocks.ModBlocks;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildingextensions.IBuildingExtension;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.workorders.IWorkOrder;
import com.minecolonies.api.colony.workorders.WorkOrderType;
import com.minecolonies.core.blocks.BlockScarecrow;
import com.minecolonies.core.colony.buildingextensions.FarmField;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingFarmer;
import com.minecolonies.core.colony.workorders.WorkOrderDecoration;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.GovernorManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Tuple;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.common.IPlantable;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Agriculture autonome (v1.5.2) — exploite chaque Fermier a sa capacite maximale (1 a 5 champs selon son niveau) :
 * 1. Assigne automatiquement les champs libres existants (FarmField) aux Fermes qui ont encore de la place.
 * 2. Choisit et diversifie automatiquement les cultures (FarmField.setSeed) a partir des graines reellement
 *    presentes dans la colonie (Ble, Carottes, Pommes de terre, Betteraves, cultures MineColonies & mods).
 * 3. En mode AUTO + Auto-Pose ON, cree les champs manquants jusqu'a la capacite max du Fermier :
 *    - Mode 1 (prioritaire) : detecte le schema de champ du Structure Pack actif et lance un WorkOrderDecoration
 *      pour que le Batisseur construise un vrai champ stylise (clotures, irrigation, epouvantail).
 *    - Mode 2 (repli si le pack n'a pas de schema de champ) : pose directement un bloc Champ / Epouvantail
 *      du stock sur un terrain fertile plat (9x9) avec dalle de chene waterlogged affleurante dessous pour irriguer,
 *      enregistre le FarmField (rayon 4) et l'assigne immediatement.
 */
public final class FarmerFieldMonitor {

    private static final int MAX_FARMER_FIELDS = 5;
    private static final int FIELD_RADIUS = 4;
    private static final int MIN_FIELD_SEPARATION = 11;
    private static final long ORDER_COOLDOWN_TICKS = 20L * 45L;

    private static final Set<String> EXCLUDED_CROP_PATHS = Set.of(
            "melon_seeds", "pumpkin_seeds", "torchflower_seeds", "pitcher_pod",
            "nether_wart", "cocoa_beans", "sweet_berries", "glow_berries", "kelp", "bamboo"
    );

    private static final Map<String, Long> LAST_FIELD_ACTION_TICK = new ConcurrentHashMap<>();

    private FarmerFieldMonitor() {
    }

    public static void resetAll() {
        LAST_FIELD_ACTION_TICK.clear();
    }

    public static void inspect(IColony colony) {
        if (colony == null || RaidCrisisManager.isUnderRaid(colony) || !(colony.getWorld() instanceof ServerLevel level)) {
            return;
        }

        List<BuildingFarmer> farmers = new ArrayList<>();
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b instanceof BuildingFarmer farmer && ColonyFacade.isBuiltAndActive(farmer)) {
                farmers.add(farmer);
            }
        }
        if (farmers.isEmpty()) {
            return;
        }

        // Collecte des champs existants et des chantiers de champs deja en cours
        List<BlockPos> existingFieldCenters = collectAllFieldPositions(colony, farmers);
        List<BlockPos> pendingFieldOrders = collectPendingFieldOrders(colony);
        Map<Item, Integer> availableSeeds = scanAvailableSeeds(colony, farmers);

        boolean allowAutoCreate = GovernorManager.getLevel(colony) == AutonomyLevel.AUTO
                && ArchitectPolicy.isAutoPlaceEnabled(colony);
        Optional<BlueprintArchitect.ResolvedFieldBlueprint> packFieldBp =
                allowAutoCreate ? BlueprintArchitect.resolveFieldBlueprint(colony) : Optional.empty();
        Item scarecrowItem = resolveFieldBlockItem();
        long now = ColonyFacade.gameTime(colony);
        String colKey = ColonyFacade.keyOf(colony);
        boolean createdOneThisCycle = false;

        for (BuildingFarmer farmer : farmers) {
            BuildingFarmer.FarmerFieldsModule module = findFieldsModule(farmer);
            if (module == null) {
                continue;
            }
            int maxFields = maxFieldsFor(farmer);
            BlockPos farmPos = farmer.getPosition();
            Component farmName = ColonyFacade.buildingDisplayName(farmer);

            // 1. Assigner automatiquement les champs libres a proximite jusqu'a capacite max
            List<FarmField> owned = ownedFields(module);
            if (owned.size() < maxFields) {
                int newlyAssigned = assignNearbyFreeFields(colony, farmer, module, owned, maxFields);
                if (newlyAssigned > 0) {
                    owned = ownedFields(module);
                    NotificationInbox.push(colony, "farmer:assigned:" + farmPos.asLong() + ":" + owned.size(),
                            Component.translatable("com.colonygovernor.msg.farmer_field_assigned",
                                    colony.getName(), farmName, owned.size(), maxFields));
                }
            }

            // 2. Choisir & diversifier automatiquement les cultures sur tous les champs sans graine
            if (!owned.isEmpty()) {
                assignMissingSeeds(colony, farmer, module, owned, availableSeeds);
            }

            // 3. Exploiter la capacite max du Fermier : construire/poser les champs manquants (1 par cycle max)
            int pendingNear = countPendingNear(pendingFieldOrders, farmPos, 48);
            int effectiveCount = owned.size() + pendingNear;
            if (effectiveCount >= maxFields) {
                continue;
            }

            if (owned.isEmpty() && pendingNear == 0 && !allowAutoCreate) {
                NotificationInbox.push(colony, "farmer:no_field:" + farmPos.asLong(), Component.translatable(
                        "com.colonygovernor.alert.farmer_no_field",
                        colony.getName(), farmName, farmPos.getX(), farmPos.getY(), farmPos.getZ()
                ));
                if (scarecrowItem != null && BlueprintArchitect.resolveFieldBlueprint(colony).isEmpty()) {
                    GovernorQuestManager.ensureRequisition(
                            colony,
                            "farm_field:" + farmPos.asLong(),
                            scarecrowItem,
                            1,
                            Component.translatable("com.colonygovernor.quest.reason.farmer_field", farmName, owned.size(), maxFields)
                    );
                }
                continue;
            }

            if (!allowAutoCreate || createdOneThisCycle) {
                continue;
            }
            long lastAct = LAST_FIELD_ACTION_TICK.getOrDefault(colKey, 0L);
            if (now - lastAct < ORDER_COOLDOWN_TICKS) {
                continue;
            }

            // Mode 1 (prioritaire) : Blueprint de champ du Structure Pack actif (construit par le Batisseur)
            if (packFieldBp.isPresent() && ColonyFacade.highestBuilderLevel(colony) >= 1) {
                if (pendingNear == 0 && canQueueFieldDecoration(colony, owned.isEmpty())) {
                    BlockPos anchor = findSpotForFieldBlueprint(
                            colony, level, farmPos, packFieldBp.get(), existingFieldCenters, pendingFieldOrders);
                    if (anchor != null && enqueueFieldBlueprintOrder(colony, packFieldBp.get(), anchor)) {
                        pendingFieldOrders.add(anchor);
                        LAST_FIELD_ACTION_TICK.put(colKey, now);
                        createdOneThisCycle = true;
                        NotificationInbox.push(colony, "farmer:bp:" + farmPos.asLong() + ":" + (effectiveCount + 1),
                                Component.translatable("com.colonygovernor.msg.farmer_field_blueprint_ordered",
                                        colony.getName(), farmName, effectiveCount + 1, maxFields,
                                        anchor.getX(), anchor.getY(), anchor.getZ()));
                        continue;
                    }
                }
            }

            // Mode 2 (repli sans schema de champ, ou si le pack n'a pas de champ) : Epouvantail direct sur 9x9
            if (packFieldBp.isEmpty() && scarecrowItem != null) {
                if (GovernorTools.countItem(colony, scarecrowItem) >= 1) {
                    BlockPos anchor = findSpotForSimpleField(
                            colony, level, farmPos, existingFieldCenters, pendingFieldOrders);
                    if (anchor != null && placeSimpleField(colony, level, farmer, module, scarecrowItem, anchor, availableSeeds)) {
                        existingFieldCenters.add(anchor);
                        LAST_FIELD_ACTION_TICK.put(colKey, now);
                        createdOneThisCycle = true;
                        int newCount = ownedFields(module).size();
                        NotificationInbox.push(colony, "farmer:placed:" + farmPos.asLong() + ":" + newCount,
                                Component.translatable("com.colonygovernor.msg.farmer_field_placed",
                                        colony.getName(), farmName, newCount, maxFields,
                                        anchor.getX(), anchor.getY(), anchor.getZ()));
                    }
                } else {
                    GovernorQuestManager.ensureRequisition(
                            colony,
                            "farm_field:" + farmPos.asLong(),
                            scarecrowItem,
                            1,
                            Component.translatable("com.colonygovernor.quest.reason.farmer_field", farmName, owned.size(), maxFields)
                    );
                }
            }
        }
    }

    /** Retourne true si la quete farm_field:* n'est plus necessaire (capacite atteinte ou champ blueprint gere). */
    public static boolean isFarmFieldQuestSatisfied(IColony colony, long posLong) {
        if (colony == null) {
            return true;
        }
        IBuilding b = colony.getServerBuildingManager().getBuilding(BlockPos.of(posLong));
        if (!(b instanceof BuildingFarmer farmer) || !ColonyFacade.isBuiltAndActive(farmer)) {
            return true;
        }
        if (BlueprintArchitect.resolveFieldBlueprint(colony).isPresent()) {
            return true;
        }
        BuildingFarmer.FarmerFieldsModule module = findFieldsModule(farmer);
        if (module == null) {
            return true;
        }
        return ownedFields(module).size() >= maxFieldsFor(farmer);
    }

    private static int maxFieldsFor(BuildingFarmer farmer) {
        return Math.max(1, Math.min(MAX_FARMER_FIELDS, farmer.getBuildingLevel()));
    }

    private static BuildingFarmer.FarmerFieldsModule findFieldsModule(BuildingFarmer farmer) {
        for (var mod : farmer.getModules()) {
            if (mod instanceof BuildingFarmer.FarmerFieldsModule fm) {
                return fm;
            }
        }
        return null;
    }

    private static List<FarmField> ownedFields(BuildingFarmer.FarmerFieldsModule module) {
        List<FarmField> out = new ArrayList<>();
        for (IBuildingExtension ext : module.getOwnedExtensions()) {
            if (ext instanceof FarmField ff) {
                out.add(ff);
            }
        }
        return out;
    }

    private static int assignNearbyFreeFields(
            IColony colony,
            BuildingFarmer farmer,
            BuildingFarmer.FarmerFieldsModule module,
            List<FarmField> owned,
            int maxFields
    ) {
        BlockPos farmPos = farmer.getPosition();
        List<FarmField> free = new ArrayList<>();
        for (IBuildingExtension ext : module.getFreeExtensions()) {
            if (ext instanceof FarmField ff && !ff.isTaken() && ff.isValidPlacement(colony)) {
                BlockPos fp = ff.getPosition();
                if (fp != null && fp.distSqr(farmPos) <= 56.0 * 56.0) {
                    free.add(ff);
                }
            }
        }
        free.sort(Comparator.comparingDouble(ff -> ff.getPosition().distSqr(farmPos)));

        int assigned = 0;
        int current = owned.size();
        for (FarmField ff : free) {
            if (current >= maxFields) {
                break;
            }
            if (module.canAssignExtension(ff) && module.assignExtension(ff)) {
                assigned++;
                current++;
            }
        }
        if (assigned > 0) {
            module.markDirty();
            colony.getServerBuildingManager().markBuildingExtensionsDirty();
        }
        return assigned;
    }

    private static void assignMissingSeeds(
            IColony colony,
            BuildingFarmer farmer,
            BuildingFarmer.FarmerFieldsModule module,
            List<FarmField> owned,
            Map<Item, Integer> availableSeeds
    ) {
        Map<Item, Integer> usedByFarmer = new HashMap<>();
        for (FarmField ff : owned) {
            ItemStack st = ff.getSeed();
            if (st != null && !st.isEmpty()) {
                usedByFarmer.merge(st.getItem(), 1, Integer::sum);
            }
        }

        boolean changed = false;
        Component farmName = ColonyFacade.buildingDisplayName(farmer);
        for (FarmField ff : owned) {
            if (ff == null || (ff.getSeed() != null && !ff.getSeed().isEmpty())) {
                continue;
            }
            Item chosen = chooseBestDiversifiedSeed(availableSeeds, usedByFarmer);
            if (chosen == null) {
                continue;
            }
            ff.setSeed(new ItemStack(chosen, 1));
            usedByFarmer.merge(chosen, 1, Integer::sum);
            changed = true;
            BlockPos fp = ff.getPosition();
            NotificationInbox.push(colony, "farmer:seed:" + fp.asLong(), Component.translatable(
                    "com.colonygovernor.msg.farmer_crop_chosen",
                    colony.getName(), farmName, chosen.getDescription()
            ));
        }

        if (changed) {
            module.markDirty();
            colony.getServerBuildingManager().markBuildingExtensionsDirty();
        }
    }

    /**
     * Choisit une culture diversifiee : privilegie les graines reellement en stock et le moins representees
     * parmi les champs du Fermier (Ble -> Carotte -> Patate -> Betterave -> cultures MineColonies/moddees).
     * Repli sur Ble si aucun stock n'est present (permet au Fermier de demander la graine via les requetes).
     */
    private static Item chooseBestDiversifiedSeed(Map<Item, Integer> availableSeeds, Map<Item, Integer> usedByFarmer) {
        if (!availableSeeds.isEmpty()) {
            Item best = null;
            int bestUsed = Integer.MAX_VALUE;
            int bestPriority = Integer.MAX_VALUE;
            int bestStock = -1;

            for (Map.Entry<Item, Integer> entry : availableSeeds.entrySet()) {
                Item item = entry.getKey();
                int stock = entry.getValue();
                if (stock <= 0) continue;
                int used = usedByFarmer.getOrDefault(item, 0);
                int prio = seedPreferenceOrder(item);

                if (used < bestUsed
                        || (used == bestUsed && prio < bestPriority)
                        || (used == bestUsed && prio == bestPriority && stock > bestStock)) {
                    best = item;
                    bestUsed = used;
                    bestPriority = prio;
                    bestStock = stock;
                }
            }
            if (best != null) {
                return best;
            }
        }
        return Items.WHEAT_SEEDS;
    }

    private static int seedPreferenceOrder(Item item) {
        if (item == Items.WHEAT_SEEDS) return 0;
        if (item == Items.CARROT) return 1;
        if (item == Items.POTATO) return 2;
        if (item == Items.BEETROOT_SEEDS) return 3;
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(item);
        if (id != null && "minecolonies".equals(id.getNamespace())) {
            return 4;
        }
        return 5;
    }

    private static Map<Item, Integer> scanAvailableSeeds(IColony colony, List<BuildingFarmer> farmers) {
        Map<Item, Integer> counts = new LinkedHashMap<>();
        List<IItemHandler> handlers = new ArrayList<>(GovernorTools.colonyStorageHandlers(colony));
        for (BuildingFarmer f : farmers) {
            List<IItemHandler> fh = f.getHandlers();
            if (fh != null) {
                handlers.addAll(fh);
            }
        }
        for (IItemHandler h : handlers) {
            if (h == null) continue;
            int slots = h.getSlots();
            for (int i = 0; i < slots; i++) {
                ItemStack st = h.getStackInSlot(i);
                if (!st.isEmpty() && isValidFarmCropSeed(st.getItem())) {
                    counts.merge(st.getItem(), st.getCount(), Integer::sum);
                }
            }
        }
        return counts;
    }

    private static boolean isValidFarmCropSeed(Item item) {
        if (item == null) {
            return false;
        }
        if (item == Items.WHEAT_SEEDS || item == Items.CARROT || item == Items.POTATO || item == Items.BEETROOT_SEEDS) {
            return true;
        }
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(item);
        if (id != null && EXCLUDED_CROP_PATHS.contains(id.getPath().toLowerCase(Locale.ROOT))) {
            return false;
        }
        if (item instanceof BlockItem bi) {
            Block blk = bi.getBlock();
            if (blk instanceof StemBlock || blk == Blocks.TORCHFLOWER_CROP || blk == Blocks.PITCHER_CROP
                    || blk == Blocks.NETHER_WART) {
                return false;
            }
            if (blk instanceof CropBlock) {
                return true;
            }
            if (id != null && "minecolonies".equals(id.getNamespace()) && blk instanceof IPlantable) {
                return true;
            }
        }
        return false;
    }

    private static List<BlockPos> collectAllFieldPositions(IColony colony, List<BuildingFarmer> farmers) {
        List<BlockPos> out = new ArrayList<>();
        for (BuildingFarmer f : farmers) {
            BuildingFarmer.FarmerFieldsModule mod = findFieldsModule(f);
            if (mod == null) continue;
            for (IBuildingExtension ext : mod.getMatchingExtension(e -> e instanceof FarmField)) {
                if (ext != null && ext.getPosition() != null) {
                    out.add(ext.getPosition());
                }
            }
            break; // getMatchingExtension interroge deja toutes les extensions de la colonie
        }
        return out;
    }

    private static List<BlockPos> collectPendingFieldOrders(IColony colony) {
        List<BlockPos> out = new ArrayList<>();
        if (colony.getWorkManager() == null) {
            return out;
        }
        for (IWorkOrder wo : colony.getWorkManager().getWorkOrders().values()) {
            if (wo instanceof WorkOrderDecoration deco && isFieldWorkOrder(deco)) {
                if (deco.getLocation() != null) {
                    out.add(deco.getLocation());
                }
            }
        }
        return out;
    }

    private static boolean isFieldWorkOrder(IWorkOrder wo) {
        String p = wo.getStructurePath() != null ? wo.getStructurePath().toLowerCase(Locale.ROOT) : "";
        String n = wo.getDisplayName() != null ? wo.getDisplayName().getString().toLowerCase(Locale.ROOT) : "";
        return p.contains("field") || p.contains("scarecrow") || n.contains("field") || n.contains("champ");
    }

    private static int countPendingNear(List<BlockPos> pendingOrders, BlockPos center, int radius) {
        double rSq = (double) radius * radius;
        int count = 0;
        for (BlockPos p : pendingOrders) {
            if (p.distSqr(center) <= rSq) {
                count++;
            }
        }
        return count;
    }

    private static boolean canQueueFieldDecoration(IColony colony, boolean urgentFirstField) {
        if (colony.getWorkManager() == null) {
            return false;
        }
        int nonFieldOrders = 0;
        int fieldOrders = 0;
        for (IWorkOrder wo : colony.getWorkManager().getWorkOrders().values()) {
            if (wo instanceof WorkOrderDecoration && isFieldWorkOrder(wo)) {
                fieldOrders++;
            } else {
                nonFieldOrders++;
            }
        }
        if (fieldOrders >= 2) {
            return false;
        }
        return urgentFirstField || nonFieldOrders < 2;
    }

    private static BlockPos findSpotForFieldBlueprint(
            IColony colony,
            ServerLevel level,
            BlockPos farmPos,
            BlueprintArchitect.ResolvedFieldBlueprint bp,
            List<BlockPos> existingFields,
            List<BlockPos> pendingOrders
    ) {
        int minSep = Math.max(MIN_FIELD_SEPARATION, (Math.max(bp.sizeX(), bp.sizeZ()) / 2) + 4);
        for (int r = 12; r <= 36; r += 3) {
            for (int dx = -r; dx <= r; dx += 3) {
                for (int dz = -r; dz <= r; dz += 3) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) {
                        continue;
                    }
                    int x = farmPos.getX() + dx;
                    int z = farmPos.getZ() + dz;
                    BlockPos probe = new BlockPos(x, farmPos.getY(), z);
                    if (!level.isLoaded(probe)) {
                        continue;
                    }
                    int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    BlockPos anchor = new BlockPos(x, y, z);

                    if (isTooCloseToAny(anchor, existingFields, minSep)
                            || isTooCloseToAny(anchor, pendingOrders, minSep)) {
                        continue;
                    }
                    Tuple<BlockPos, BlockPos> corners = bp.cornersAt(anchor);
                    BlockPos c1 = corners.getA();
                    BlockPos c2 = corners.getB();
                    if (!BlueprintArchitect.isBoxInsideColony(colony, level, anchor, c1, c2)) {
                        continue;
                    }
                    if (!BlueprintArchitect.isBoxClearOfBuildings(colony, c1, c2, 4)) {
                        continue;
                    }
                    if (isFlatFarmableArea(level, anchor, c1, c2, 2, false)) {
                        return anchor;
                    }
                }
            }
        }
        return null;
    }

    private static boolean enqueueFieldBlueprintOrder(
            IColony colony,
            BlueprintArchitect.ResolvedFieldBlueprint bp,
            BlockPos anchor
    ) {
        try {
            WorkOrderDecoration wo = WorkOrderDecoration.create(
                    WorkOrderType.BUILD,
                    bp.packMeta().getName(),
                    bp.blueprintPath(),
                    bp.blueprintName(),
                    anchor,
                    0,
                    false,
                    0
            );
            colony.getWorkManager().addWorkOrder(wo, false);
            return true;
        } catch (RuntimeException e) {
            ColonyGovernorMod.LOGGER.warn("[Colony Governor] Failed to create field WorkOrderDecoration '{}' at {}",
                    bp.blueprintPath(), anchor, e);
            return false;
        }
    }

    private static BlockPos findSpotForSimpleField(
            IColony colony,
            ServerLevel level,
            BlockPos farmPos,
            List<BlockPos> existingFields,
            List<BlockPos> pendingOrders
    ) {
        for (int r = 10; r <= 34; r += 3) {
            for (int dx = -r; dx <= r; dx += 3) {
                for (int dz = -r; dz <= r; dz += 3) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) {
                        continue;
                    }
                    int x = farmPos.getX() + dx;
                    int z = farmPos.getZ() + dz;
                    BlockPos probe = new BlockPos(x, farmPos.getY(), z);
                    if (!level.isLoaded(probe)) {
                        continue;
                    }
                    int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    BlockPos anchor = new BlockPos(x, y, z);

                    if (isTooCloseToAny(anchor, existingFields, MIN_FIELD_SEPARATION)
                            || isTooCloseToAny(anchor, pendingOrders, MIN_FIELD_SEPARATION)) {
                        continue;
                    }
                    BlockPos c1 = anchor.offset(-FIELD_RADIUS, 0, -FIELD_RADIUS);
                    BlockPos c2 = anchor.offset(FIELD_RADIUS, 2, FIELD_RADIUS);
                    if (!BlueprintArchitect.isBoxInsideColony(colony, level, anchor, c1, c2)) {
                        continue;
                    }
                    if (!BlueprintArchitect.isBoxClearOfBuildings(colony, c1, c2, 4)) {
                        continue;
                    }
                    if (isFlatFarmableArea(level, anchor, c1, c2, 1, true)) {
                        return anchor;
                    }
                }
            }
        }
        return null;
    }

    private static boolean placeSimpleField(
            IColony colony,
            ServerLevel level,
            BuildingFarmer farmer,
            BuildingFarmer.FarmerFieldsModule module,
            Item scarecrowItem,
            BlockPos anchor,
            Map<Item, Integer> availableSeeds
    ) {
        Block scarecrow = ModBlocks.blockScarecrow;
        if (scarecrow == null || !level.isLoaded(anchor)) {
            return false;
        }
        if (!level.getBlockState(anchor).canBeReplaced() || !level.getBlockState(anchor.above()).canBeReplaced()) {
            return false;
        }
        if (!GovernorTools.consumeItem(colony, scarecrowItem, 1)) {
            return false;
        }

        // Pose une dalle de chene superieure waterlogged sous l'epouvantail pour irriguer le 9x9 sans trou d'eau
        BlockPos belowPos = anchor.below();
        BlockState prevBelow = level.getBlockState(belowPos);
        BlockState waterSlab = Blocks.OAK_SLAB.defaultBlockState()
                .setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP)
                .setValue(BlockStateProperties.WATERLOGGED, true);
        if (waterSlab.isFaceSturdy(level, belowPos, Direction.UP)) {
            level.setBlock(belowPos, waterSlab, 3);
        }

        BlockState lower = scarecrow.defaultBlockState().setValue(BlockScarecrow.HALF, DoubleBlockHalf.LOWER);
        BlockState upper = scarecrow.defaultBlockState().setValue(BlockScarecrow.HALF, DoubleBlockHalf.UPPER);
        if (!level.setBlock(anchor, lower, 3)) {
            level.setBlock(belowPos, prevBelow, 3);
            GovernorTools.depositItem(colony, new ItemStack(scarecrowItem, 1));
            return false;
        }
        level.setBlock(anchor.above(), upper, 3);

        try {
            FarmField field = FarmField.create(anchor, level);
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                field.setRadius(dir, FIELD_RADIUS);
            }
            colony.getServerBuildingManager().addBuildingExtension(field);
            if (module.canAssignExtension(field)) {
                module.assignExtension(field);
            }
            List<FarmField> owned = ownedFields(module);
            assignMissingSeeds(colony, farmer, module, owned, availableSeeds);
            module.markDirty();
            colony.getServerBuildingManager().markBuildingExtensionsDirty();
            return true;
        } catch (RuntimeException e) {
            ColonyGovernorMod.LOGGER.warn("[Colony Governor] Failed to register simple FarmField at {}", anchor, e);
            level.setBlock(anchor.above(), Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(anchor, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(belowPos, prevBelow, 3);
            GovernorTools.depositItem(colony, new ItemStack(scarecrowItem, 1));
            return false;
        }
    }

    private static boolean isFlatFarmableArea(
            ServerLevel level,
            BlockPos anchor,
            BlockPos c1,
            BlockPos c2,
            int maxSlope,
            boolean requireFertileSoil
    ) {
        if (!level.getBlockState(anchor).canBeReplaced() || !level.getBlockState(anchor.above()).canBeReplaced()) {
            return false;
        }
        int minX = Math.min(c1.getX(), c2.getX());
        int maxX = Math.max(c1.getX(), c2.getX());
        int minZ = Math.min(c1.getZ(), c2.getZ());
        int maxZ = Math.max(c1.getZ(), c2.getZ());
        int step = Math.max(2, (maxX - minX) / 4);

        int minY = anchor.getY();
        int maxY = anchor.getY();
        int fertileSamples = 0;
        int totalSamples = 0;

        for (int x = minX; x <= maxX; x += step) {
            for (int z = minZ; z <= maxZ; z += step) {
                BlockPos loadCheck = new BlockPos(x, anchor.getY(), z);
                if (!level.isLoaded(loadCheck)) {
                    return false;
                }
                int hy = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                BlockPos groundPos = new BlockPos(x, hy - 1, z);
                BlockState ground = level.getBlockState(groundPos);
                if (!ground.isSolid() || !ground.getFluidState().isEmpty() || ground.is(BlockTags.LOGS)) {
                    return false;
                }
                totalSamples++;
                if (ground.is(Blocks.GRASS_BLOCK) || ground.is(Blocks.DIRT) || ground.is(Blocks.COARSE_DIRT)
                        || ground.is(Blocks.FARMLAND) || ground.is(Blocks.PODZOL)) {
                    fertileSamples++;
                }
                minY = Math.min(minY, hy);
                maxY = Math.max(maxY, hy);
                if (maxY - minY > maxSlope) {
                    return false;
                }
            }
        }
        return !requireFertileSoil || (totalSamples > 0 && fertileSamples * 4 >= totalSamples * 3);
    }

    private static boolean isTooCloseToAny(BlockPos candidate, List<BlockPos> others, int minDist) {
        double minSq = (double) minDist * minDist;
        for (BlockPos p : others) {
            if (p != null && p.distSqr(candidate) < minSq) {
                return true;
            }
        }
        return false;
    }

    private static Item resolveFieldBlockItem() {
        if (ModBlocks.blockScarecrow != null) {
            return ModBlocks.blockScarecrow.asItem();
        }
        for (String id : new String[]{"minecolonies:blockhutfield", "minecolonies:field"}) {
            ResourceLocation rl = ResourceLocation.tryParse(id);
            if (rl != null) {
                Item item = ForgeRegistries.ITEMS.getValue(rl);
                if (item != null) {
                    return item;
                }
            }
        }
        return null;
    }
}
