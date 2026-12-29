package com.mirage.colonygovernor.core;

import com.ldtteam.structurize.blueprints.v1.Blueprint;
import com.ldtteam.structurize.storage.StructurePackMeta;
import com.ldtteam.structurize.storage.StructurePacks;
import com.minecolonies.api.IMinecoloniesAPI;
import com.minecolonies.api.blocks.ModBlocks;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.ITownHall;
import com.minecolonies.api.research.IGlobalResearchTree;
import com.minecolonies.api.research.IResearchManager;
import com.minecolonies.api.tileentities.AbstractTileEntityColonyBuilding;
import com.minecolonies.core.util.ChunkDataHelper;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.GovernorSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Tuple;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.registries.ForgeRegistries;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Moteur Architecte reel (v1.5.1) :
 * - Marge mur-a-mur reelle configurable (7 blocs par defaut, 12 blocs autour des Fermes, 8 blocs autour de l'HdV).
 * - Scan respectant les 3 couronnes (Couronne 1 Entrepot/Coeur Civique 12..28b -> Couronne 2 Urbaine -> Couronne 3 Peripherie)
 *   pour eviter que les fermes/mines n'accaparent le centre-ville ou ne repoussent l'Entrepot loin de l'HdV.
 * - Tolerance de nivellement legere (5 blocs) pour l'Entrepot au centre-ville afin d'assurer une logistique fluide.
 */
public final class BlueprintArchitect {

    private static final int DEFAULT_CLEARANCE_MARGIN = 7;
    private static final int FARM_CLEARANCE_MARGIN = 12;
    private static final int TOWNHALL_CLEARANCE_MARGIN = 8;

    public record HutSpec(
            String canonicalKey,
            String blockId,
            List<String> blueprintCandidates
    ) {
        public Block resolveBlock() {
            Block b = ForgeRegistries.BLOCKS.getValue(ResourceLocation.fromNamespaceAndPath("minecolonies", blockId));
            return (b != null && b != Blocks.AIR) ? b : null;
        }
    }

    public record ResolvedBlueprint(
            HutSpec spec,
            Block hutBlock,
            Component realBlockName,
            StructurePackMeta packMeta,
            String blueprintPath,
            String blueprintName,
            int sizeX,
            int sizeY,
            int sizeZ,
            BlockPos primaryOffset
    ) {
        public Tuple<BlockPos, BlockPos> cornersAt(BlockPos anchor) {
            BlockPos c1 = anchor.subtract(primaryOffset);
            BlockPos c2 = c1.offset(Math.max(0, sizeX - 1), Math.max(0, sizeY - 1), Math.max(0, sizeZ - 1));
            return new Tuple<>(c1, c2);
        }
    }

    public record PlacementCandidate(BlockPos anchor, boolean requiresClaim, Tuple<BlockPos, BlockPos> corners) {
    }

    public record ResolvedFieldBlueprint(
            StructurePackMeta packMeta,
            String blueprintPath,
            String blueprintName,
            int sizeX,
            int sizeY,
            int sizeZ,
            BlockPos primaryOffset
    ) {
        public Tuple<BlockPos, BlockPos> cornersAt(BlockPos anchor) {
            BlockPos c1 = anchor.subtract(primaryOffset);
            BlockPos c2 = c1.offset(Math.max(0, sizeX - 1), Math.max(0, sizeY - 1), Math.max(0, sizeZ - 1));
            return new Tuple<>(c1, c2);
        }
    }

    private static final Map<String, Optional<ResolvedBlueprint>> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Optional<ResolvedFieldBlueprint>> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> AUTO_CLAIM_ENABLED = new ConcurrentHashMap<>();

    public static int baseClearanceMargin() {
        return GovernorConfig.SERVER_SPEC.isLoaded()
                ? GovernorConfig.SERVER.buildingSpacingMargin.get()
                : DEFAULT_CLEARANCE_MARGIN;
    }

    public static boolean isAutoClaimEnabled(IColony colony) {
        boolean def = !GovernorConfig.SERVER_SPEC.isLoaded() || GovernorConfig.SERVER.autoClaimChunks.get();
        return AUTO_CLAIM_ENABLED.getOrDefault(ColonyFacade.keyOf(colony), def);
    }

    public static void setAutoClaimEnabled(IColony colony, boolean enabled) {
        AUTO_CLAIM_ENABLED.put(ColonyFacade.keyOf(colony), enabled);
    }

    public static boolean toggleAutoClaim(IColony colony) {
        boolean next = !isAutoClaimEnabled(colony);
        AUTO_CLAIM_ENABLED.put(ColonyFacade.keyOf(colony), next);
        GovernorSavedData.saveColonySettings(colony);
        return next;
    }

    public static void resetClaimSettings() {
        AUTO_CLAIM_ENABLED.clear();
    }

    private BlueprintArchitect() {
    }

    public static void clearCache() {
        CACHE.clear();
        FIELD_CACHE.clear();
    }

    public static boolean isUnlockedByResearch(IColony colony, Block hutBlock) {
        if (colony == null || hutBlock == null) {
            return true;
        }
        try {
            IResearchManager rm = colony.getResearchManager();
            IGlobalResearchTree globalTree = IGlobalResearchTree.getInstance();
            if (rm == null || globalTree == null) {
                return true;
            }
            ResourceLocation effectId = rm.getResearchEffectIdFrom(hutBlock);
            if (effectId == null) {
                return true;
            }
            if (!globalTree.hasResearchEffect(effectId)) {
                return true;
            }
            return rm.getResearchEffects() != null && rm.getResearchEffects().getEffectStrength(effectId) > 0.0;
        } catch (RuntimeException e) {
            ColonyGovernorMod.LOGGER.warn("[Colony Governor] Research check failed for {}", hutBlock, e);
            return true;
        }
    }

    public static int cleanupGhostHuts(IColony colony) {
        if (colony == null || !(colony.getWorld() instanceof ServerLevel level)) {
            return 0;
        }
        List<IBuilding> ghosts = new ArrayList<>();
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null || b.isBuilt() || b.getBuildingLevel() > 0 || b instanceof ITownHall) {
                continue;
            }
            String bpPath = b.getBlueprintPath();
            if (bpPath == null || bpPath.isBlank() || !bpPath.endsWith(".blueprint")) {
                ghosts.add(b);
            }
        }
        if (ghosts.isEmpty()) {
            return 0;
        }

        Set<ServerPlayer> subscribers = collectSubscribers(colony);
        int cleaned = 0;
        for (IBuilding ghost : ghosts) {
            BlockPos pos = ghost.getPosition();
            if (!level.isLoaded(pos)) {
                continue;
            }
            Block block = level.getBlockState(pos).getBlock();
            Component blockName = block != Blocks.AIR ? block.getName() : ColonyFacade.buildingDisplayName(ghost);

            try {
                colony.getServerBuildingManager().removeBuilding(ghost, subscribers);
                if (block != Blocks.AIR) {
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                    GovernorTools.depositItem(colony, new ItemStack(block.asItem(), 1));
                }
                cleaned++;
                NotificationInbox.push(colony, "ghost_clean:" + pos.asLong(), Component.translatable(
                        "com.colonygovernor.msg.ghost_cleaned",
                        colony.getName(), blockName, pos.getX(), pos.getY(), pos.getZ()
                ));
            } catch (RuntimeException e) {
                ColonyGovernorMod.LOGGER.warn("[Colony Governor] Failed to clean ghost hut at {}", pos, e);
            }
        }
        return cleaned;
    }

    private static Set<ServerPlayer> collectSubscribers(IColony colony) {
        Set<ServerPlayer> out = new HashSet<>();
        var players = colony.getMessagePlayerEntities();
        if (players != null) {
            for (Player p : players) {
                if (p instanceof ServerPlayer sp) {
                    out.add(sp);
                }
            }
        }
        return out;
    }

    public static HutSpec specForKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return null;
        }
        String k = rawKey.toLowerCase(Locale.ROOT);
        if (k.contains("builder")) return new HutSpec("builder", "blockhutbuilder", List.of("builder1.blueprint"));
        if (k.contains("forester") || k.contains("lumberjack")) return new HutSpec("lumberjack", "blockhutlumberjack", List.of("forester1.blueprint", "lumberjack1.blueprint"));
        if (k.contains("miner")) return new HutSpec("miner", "blockhutminer", List.of("miner1.blueprint"));
        if (k.contains("warehouse")) return new HutSpec("warehouse", "blockhutwarehouse", List.of("warehouse1.blueprint"));
        if (k.contains("deliveryman") || k.contains("courier")) return new HutSpec("deliveryman", "blockhutdeliveryman", List.of("courier1.blueprint", "deliveryman1.blueprint"));
        if (k.contains("cook") || k.contains("restaurant") || k.contains("dining")) return new HutSpec("cook", "blockhutcook", List.of("restaurant1.blueprint", "cook1.blueprint", "dininghall1.blueprint"));
        if (k.contains("farmer") || k.contains("farm")) return new HutSpec("farmer", "blockhutfarmer", List.of("farm1.blueprint", "farmer1.blueprint"));
        if (k.contains("guardtower") || k.contains("guard")) return new HutSpec("guardtower", "blockhutguardtower", List.of("guardtower1.blueprint"));
        if (k.contains("hospital")) return new HutSpec("hospital", "blockhuthospital", List.of("hospital1.blueprint"));
        if (k.contains("citizen") || k.contains("residence") || k.contains("house")) return new HutSpec("citizen", "blockhutcitizen", List.of("residence1.blueprint", "citizen1.blueprint", "house1.blueprint"));
        if (k.contains("blacksmith")) return new HutSpec("blacksmith", "blockhutblacksmith", List.of("blacksmith1.blueprint"));
        if (k.contains("sawmill")) return new HutSpec("sawmill", "blockhutsawmill", List.of("sawmill1.blueprint"));
        if (k.contains("stonemason")) return new HutSpec("stonemason", "blockhutstonemason", List.of("stonemason1.blueprint"));
        if (k.contains("smeltery")) return new HutSpec("smeltery", "blockhutsmeltery", List.of("smeltery1.blueprint"));
        if (k.contains("baker")) return new HutSpec("baker", "blockhutbaker", List.of("baker1.blueprint"));
        if (k.contains("fletcher")) return new HutSpec("fletcher", "blockhutfletcher", List.of("fletcher1.blueprint"));
        if (k.contains("university")) return new HutSpec("university", "blockhutuniversity", List.of("university1.blueprint"));
        if (k.contains("school")) return new HutSpec("school", "blockhutschool", List.of("school1.blueprint"));
        if (k.contains("tavern")) return new HutSpec("tavern", "blockhuttavern", List.of("tavern1.blueprint"));
        if (k.contains("mystical")) return new HutSpec("mysticalsite", "blockhutmysticalsite", List.of("mysticalsite1.blueprint"));
        if (k.contains("fisher")) return new HutSpec("fisherman", "blockhutfisherman", List.of("fisherman1.blueprint", "fisher1.blueprint"));
        if (k.contains("barracks")) return new HutSpec("barracks", "blockhutbarracks", List.of("barracks1.blueprint"));
        if (k.contains("archery")) return new HutSpec("archery", "blockhutarchery", List.of("archery1.blueprint"));
        if (k.contains("combat")) return new HutSpec("combatacademy", "blockhutcombatacademy", List.of("combatacademy1.blueprint"));
        if (k.contains("library")) return new HutSpec("library", "blockhutlibrary", List.of("library1.blueprint"));
        if (k.contains("graveyard")) return new HutSpec("graveyard", "blockhutgraveyard", List.of("graveyard1.blueprint"));
        if (k.contains("composter")) return new HutSpec("composter", "blockhutcomposter", List.of("composter1.blueprint"));
        if (k.contains("cowboy")) return new HutSpec("cowboy", "blockhutcowboy", List.of("cowboy1.blueprint"));
        if (k.contains("shepherd")) return new HutSpec("shepherd", "blockhutshepherd", List.of("shepherd1.blueprint"));
        if (k.contains("swine")) return new HutSpec("swineherder", "blockhutswineherder", List.of("swineherder1.blueprint"));
        if (k.contains("chicken")) return new HutSpec("chickenherder", "blockhutchickenherder", List.of("chickenherder1.blueprint"));
        if (k.contains("rabbit")) return new HutSpec("rabbithutch", "blockhutrabbithutch", List.of("rabbithutch1.blueprint"));
        if (k.contains("beekeeper")) return new HutSpec("beekeeper", "blockhutbeekeeper", List.of("beekeeper1.blueprint"));
        if (k.contains("plantation")) return new HutSpec("plantation", "blockhutplantation", List.of("plantation1.blueprint"));
        if (k.contains("florist")) return new HutSpec("florist", "blockhutflorist", List.of("florist1.blueprint"));
        if (k.contains("glassblower")) return new HutSpec("glassblower", "blockhutglassblower", List.of("glassblower1.blueprint"));
        if (k.contains("crusher")) return new HutSpec("crusher", "blockhutcrusher", List.of("crusher1.blueprint"));
        if (k.contains("stonesmeltery")) return new HutSpec("stonesmeltery", "blockhutstonesmeltery", List.of("stonesmeltery1.blueprint"));
        if (k.contains("dyer")) return new HutSpec("dyer", "blockhutdyer", List.of("dyer1.blueprint"));
        if (k.contains("mechanic")) return new HutSpec("mechanic", "blockhutmechanic", List.of("mechanic1.blueprint"));
        if (k.contains("concrete")) return new HutSpec("concretemixer", "blockhutconcretemixer", List.of("concretemixer1.blueprint"));
        if (k.contains("sifter")) return new HutSpec("sifter", "blockhutsifter", List.of("sifter1.blueprint"));
        if (k.contains("enchanter")) return new HutSpec("enchanter", "blockhutenchanter", List.of("enchanter1.blueprint"));
        if (k.contains("nethermine")) return new HutSpec("nethermine", "blockhutnetherminer", List.of("nethermine1.blueprint", "netherminer1.blueprint"));
        if (k.contains("alchemist")) return new HutSpec("alchemist", "blockhutalchemist", List.of("alchemist1.blueprint"));
        if (k.contains("quarry")) return new HutSpec("quarry", "blockhutquarry", List.of("quarry1.blueprint"));
        return null;
    }

    public static String activePackName(IColony colony) {
        String pack = colony.getStructurePack();
        if (pack != null && !pack.isBlank() && StructurePacks.hasPack(pack)) {
            return pack;
        }
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th != null) {
            if (th.getStructurePack() != null && !th.getStructurePack().isBlank()
                    && StructurePacks.hasPack(th.getStructurePack())) {
                return th.getStructurePack();
            }
            if (th.getTileEntity() != null && th.getTileEntity().getStructurePack() != null) {
                String thPack = th.getTileEntity().getStructurePack().getName();
                if (thPack != null && !thPack.isBlank() && StructurePacks.hasPack(thPack)) {
                    return thPack;
                }
            }
        }
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b != null && b.getStructurePack() != null && !b.getStructurePack().isBlank()
                    && StructurePacks.hasPack(b.getStructurePack())) {
                return b.getStructurePack();
            }
        }
        return "";
    }

    public static Optional<ResolvedBlueprint> resolveBlueprint(IColony colony, String buildingKey) {
        HutSpec spec = specForKey(buildingKey);
        if (spec == null) {
            return Optional.empty();
        }
        Block hutBlock = spec.resolveBlock();
        if (hutBlock == null) {
            return Optional.empty();
        }
        String packName = activePackName(colony);
        if (packName.isBlank()) {
            return Optional.empty();
        }

        String cacheKey = packName + "#" + spec.canonicalKey();
        return CACHE.computeIfAbsent(cacheKey, k -> lookupVerifiedBlueprint(packName, spec, hutBlock));
    }

    /**
     * Recherche un schema de champ (contenant BlockScarecrow) dans le Structure Pack actif.
     * Privilegie les variantes compactes (<= 17x17) avant d'elargir jusqu'a 23x23.
     */
    public static Optional<ResolvedFieldBlueprint> resolveFieldBlueprint(IColony colony) {
        if (colony == null) {
            return Optional.empty();
        }
        String packName = activePackName(colony);
        if (packName.isBlank()) {
            return Optional.empty();
        }
        return FIELD_CACHE.computeIfAbsent(packName, BlueprintArchitect::lookupVerifiedFieldBlueprint);
    }

    private static Optional<ResolvedFieldBlueprint> lookupVerifiedFieldBlueprint(String packName) {
        StructurePackMeta packMeta = StructurePacks.getStructurePack(packName);
        Block scarecrow = ModBlocks.blockScarecrow;
        if (packMeta == null || scarecrow == null) {
            return Optional.empty();
        }
        try {
            // 1. Champ compact ayant l'Epouvantail comme bloc primaire
            Blueprint compact = StructurePacks.findBlueprint(packMeta.getName(), bp -> isMatchingFieldBlueprint(bp, scarecrow, 17));
            if (compact != null) {
                String path = extractVerifiedPath(packMeta, compact, null);
                if (path != null) {
                    return Optional.of(buildResolvedField(packMeta, path, compact));
                }
            }
            // 2. Champ plus grand (jusqu'a 23x23)
            Blueprint larger = StructurePacks.findBlueprint(packMeta.getName(), bp -> isMatchingFieldBlueprint(bp, scarecrow, 23));
            if (larger != null) {
                String path = extractVerifiedPath(packMeta, larger, null);
                if (path != null) {
                    return Optional.of(buildResolvedField(packMeta, path, larger));
                }
            }
            // 3. Repli par noms usuels de champs dans les Structure Packs MineColonies
            List<String> names = List.of(
                    "field.blueprint", "field1.blueprint", "farmfield.blueprint", "farmfield1.blueprint",
                    "smallfield.blueprint", "wheatfield.blueprint", "scarecrow.blueprint"
            );
            for (String candidate : names) {
                Path foundPath = StructurePacks.findBlueprint(packMeta.getName(), candidate);
                if (foundPath != null) {
                    Blueprint bp = StructurePacks.getBlueprint(packMeta.getName(), foundPath);
                    if (bp != null && bp.getSizeX() <= 23 && bp.getSizeZ() <= 23
                            && blueprintContainsBlock(bp, scarecrow)) {
                        String path = extractVerifiedPath(packMeta, bp, foundPath);
                        if (path != null) {
                            return Optional.of(buildResolvedField(packMeta, path, bp));
                        }
                    }
                }
            }
        } catch (RuntimeException e) {
            ColonyGovernorMod.LOGGER.warn("[Colony Governor] Field blueprint lookup failed for pack '{}'", packName, e);
        }
        return Optional.empty();
    }

    private static boolean isMatchingFieldBlueprint(Blueprint bp, Block scarecrow, int maxFootprint) {
        if (bp == null || bp.getSizeX() > maxFootprint || bp.getSizeZ() > maxFootprint) {
            return false;
        }
        String fn = bp.getFileName();
        if (fn != null) {
            String lower = fn.toLowerCase(Locale.ROOT);
            if (lower.contains("plantation") || lower.contains("farmer") || lower.contains("farm1")
                    || lower.contains("farm2") || lower.contains("farm3") || lower.contains("farm4") || lower.contains("farm5")) {
                // Evite de confondre la cabane de Fermier ou un champ de Plantation avec un champ de Ferme
                if (!lower.contains("field")) {
                    return false;
                }
            }
        }
        BlockPos primary = bp.getPrimaryBlockOffset();
        if (primary != null) {
            try {
                if (bp.getBlockState(primary).is(scarecrow)) {
                    return true;
                }
            } catch (RuntimeException ignored) {
            }
        }
        return false;
    }

    private static boolean blueprintContainsBlock(Blueprint bp, Block target) {
        BlockPos primary = bp.getPrimaryBlockOffset();
        if (primary != null) {
            try {
                if (bp.getBlockState(primary).is(target)) {
                    return true;
                }
            } catch (RuntimeException ignored) {
            }
        }
        int sx = bp.getSizeX();
        int sy = bp.getSizeY();
        int sz = bp.getSizeZ();
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                for (int y = 0; y < sy; y++) {
                    try {
                        if (bp.getBlockState(new BlockPos(x, y, z)).is(target)) {
                            return true;
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        }
        return false;
    }

    private static ResolvedFieldBlueprint buildResolvedField(StructurePackMeta packMeta, String verifiedPath, Blueprint bp) {
        int sx = Math.max(5, bp.getSizeX());
        int sy = Math.max(3, bp.getSizeY());
        int sz = Math.max(5, bp.getSizeZ());
        BlockPos offset = bp.getPrimaryBlockOffset() != null
                ? bp.getPrimaryBlockOffset()
                : new BlockPos(sx / 2, 1, sz / 2);
        String display = (bp.getName() != null && !bp.getName().isBlank()) ? bp.getName() : "Field";
        return new ResolvedFieldBlueprint(packMeta, verifiedPath, display, sx, sy, sz, offset);
    }

    /** Utilitaire public de verification de collision d'une emprise XZ contre tous les batiments existants. */
    public static boolean isBoxClearOfBuildings(IColony colony, BlockPos c1, BlockPos c2, int margin) {
        return isFootprintClearOfBuildings(colony, c1, c2, margin, false);
    }

    /** Utilitaire public verifiant que les 4 coins et le centre sont dans la colonie. */
    public static boolean isBoxInsideColony(IColony colony, ServerLevel level, BlockPos anchor, BlockPos c1, BlockPos c2) {
        return isFootprintInsideColony(colony, level, anchor, c1, c2);
    }

    private static Optional<ResolvedBlueprint> lookupVerifiedBlueprint(String packName, HutSpec spec, Block hutBlock) {
        StructurePackMeta packMeta = StructurePacks.getStructurePack(packName);
        if (packMeta == null) {
            return Optional.empty();
        }
        Component realBlockName = hutBlock.getName();

        try {
            Blueprint foundBp = StructurePacks.findBlueprint(packMeta.getName(), bp -> isMatchingLevel1Blueprint(bp, hutBlock));
            if (foundBp != null) {
                String verifiedPath = extractVerifiedPath(packMeta, foundBp, null);
                if (verifiedPath != null) {
                    return Optional.of(buildResolved(spec, hutBlock, realBlockName, packMeta, verifiedPath, foundBp));
                }
            }

            for (String candidate : spec.blueprintCandidates()) {
                Path foundPath = StructurePacks.findBlueprint(packMeta.getName(), candidate);
                if (foundPath != null) {
                    Blueprint bp = StructurePacks.getBlueprint(packMeta.getName(), foundPath);
                    if (bp != null) {
                        String verifiedPath = extractVerifiedPath(packMeta, bp, foundPath);
                        if (verifiedPath != null) {
                            return Optional.of(buildResolved(spec, hutBlock, realBlockName, packMeta, verifiedPath, bp));
                        }
                    }
                }
            }
        } catch (RuntimeException e) {
            ColonyGovernorMod.LOGGER.warn("[Colony Governor] Blueprint lookup failed for {}:{}", packName, spec.canonicalKey(), e);
        }

        ColonyGovernorMod.LOGGER.warn("[Colony Governor] No verified L1 blueprint found in pack '{}' for {}", packName, spec.canonicalKey());
        return Optional.empty();
    }

    private static boolean isMatchingLevel1Blueprint(Blueprint bp, Block hutBlock) {
        if (bp == null) {
            return false;
        }
        String fn = bp.getFileName();
        if (fn == null || fn.isBlank()) {
            return false;
        }
        String lower = fn.toLowerCase(Locale.ROOT);
        String base = lower.endsWith(".blueprint") ? lower.substring(0, lower.length() - ".blueprint".length()) : lower;
        if (!base.matches(".*(?<!\\d)1$")) {
            return false;
        }
        BlockPos primary = bp.getPrimaryBlockOffset();
        if (primary != null) {
            try {
                if (bp.getBlockState(primary).is(hutBlock)) {
                    return true;
                }
            } catch (RuntimeException ignored) {
            }
        }
        return false;
    }

    private static String extractVerifiedPath(StructurePackMeta packMeta, Blueprint bp, Path knownFilePath) {
        List<String> candidates = new ArrayList<>();
        Path rawPath = knownFilePath != null ? knownFilePath : bp.getFilePath();
        String fileName = bp.getFileName();

        if (rawPath != null) {
            String sub = packMeta.getSubPath(rawPath);
            if (sub != null && !sub.isBlank()) {
                String clean = normalizeSlashes(sub);
                if (clean.endsWith(".blueprint")) {
                    candidates.add(clean);
                } else if (fileName != null && !fileName.isBlank()) {
                    String fn = fileName.endsWith(".blueprint") ? fileName : (fileName + ".blueprint");
                    candidates.add(clean.endsWith("/") ? (clean + fn) : (clean + "/" + fn));
                }
            }
        }
        if (fileName != null && !fileName.isBlank()) {
            String fn = fileName.endsWith(".blueprint") ? fileName : (fileName + ".blueprint");
            Path byName = StructurePacks.findBlueprint(packMeta.getName(), fn);
            if (byName != null) {
                String sub = packMeta.getSubPath(byName);
                if (sub != null && !sub.isBlank()) {
                    candidates.add(normalizeSlashes(sub));
                }
            }
            candidates.add(fn);
        }

        for (String cand : candidates) {
            if (cand == null || !cand.endsWith(".blueprint")) {
                continue;
            }
            String norm = packMeta.getNormalizedSubPath(cand);
            if (norm != null && norm.endsWith(".blueprint") && canLoadBlueprint(packMeta.getName(), norm)) {
                return norm;
            }
            if (canLoadBlueprint(packMeta.getName(), cand)) {
                return cand;
            }
        }
        return null;
    }

    private static boolean canLoadBlueprint(String packName, String path) {
        try {
            return StructurePacks.getBlueprint(packName, path) != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String normalizeSlashes(String raw) {
        String s = raw.replace('\\', '/').trim();
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        return s;
    }

    private static ResolvedBlueprint buildResolved(
            HutSpec spec,
            Block hutBlock,
            Component realBlockName,
            StructurePackMeta packMeta,
            String verifiedPath,
            Blueprint bp
    ) {
        int sx = Math.max(5, bp.getSizeX());
        int sy = Math.max(4, bp.getSizeY());
        int sz = Math.max(5, bp.getSizeZ());
        BlockPos offset = bp.getPrimaryBlockOffset() != null
                ? bp.getPrimaryBlockOffset()
                : new BlockPos(sx / 2, 1, sz / 2);
        String bpDisplay = (bp.getName() != null && !bp.getName().isBlank())
                ? bp.getName()
                : realBlockName.getString();
        return new ResolvedBlueprint(spec, hutBlock, realBlockName, packMeta, verifiedPath, bpDisplay, sx, sy, sz, offset);
    }

    public static BlockPos findValidPlacement(IColony colony, ServerLevel level, ResolvedBlueprint resolved, GovernorTools.ToolSet tools) {
        PlacementCandidate cand = findPlacementCandidate(colony, level, resolved, tools);
        return cand != null ? cand.anchor() : null;
    }

    /**
     * Passe 1 : cherche dans la couronne preferee du quartier (avec marge mur-a-mur).
     * Passe 1b : repli dans le territoire claim (couronne plus serree / marge 5b pour le Coeur Civique).
     * Passe 2 : si Auto-Claim actif, etend proprement en bordure sans empieter sur une autre colonie.
     */
    public static PlacementCandidate findPlacementCandidate(IColony colony, ServerLevel level, ResolvedBlueprint resolved, GovernorTools.ToolSet tools) {
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null) {
            return null;
        }
        BlockPos center = th.getPosition();
        Player officer = null;
        var players = colony.getMessagePlayerEntities();
        if (players != null && !players.isEmpty()) {
            officer = players.iterator().next();
        }

        String key = resolved.spec().canonicalKey();
        int maxR = tools.maxPlacementRadius();
        int step = tools.placementStep();
        int prefMinR = ColonyDistricts.preferredScanMinRadius(key);
        int margin = baseClearanceMargin();
        boolean isWarehouse = "warehouse".equals(key);

        // Pour l'Entrepot : tente d'abord le Coeur Civique (12..34) avec tolerance de pente 5 blocs
        if (isWarehouse) {
            PlacementCandidate centralWh = scanForSpot(colony, level, center, resolved, officer, 12, Math.min(36, maxR), Math.min(step, 3), false, margin, 5);
            if (centralWh != null) {
                return centralWh;
            }
            if (margin > 5) {
                centralWh = scanForSpot(colony, level, center, resolved, officer, 12, Math.min(36, maxR), Math.min(step, 3), false, 5, 5);
                if (centralWh != null) {
                    return centralWh;
                }
            }
        }

        // Passe 1 : couronne preferee du quartier dans le territoire deja claim
        int startR = Math.min(prefMinR, Math.max(12, maxR - 8));
        PlacementCandidate inside = scanForSpot(colony, level, center, resolved, officer, startR, maxR, step, false, margin, isWarehouse ? 5 : 3);
        if (inside != null) {
            return inside;
        }

        // Passe 1b : si la couronne preferee etait pleine/hors frontiere, repli vers l'interieur dans le territoire claim
        if (startR > 16) {
            PlacementCandidate fallbackInside = scanForSpot(colony, level, center, resolved, officer, 16, startR, step, false, margin, 3);
            if (fallbackInside != null) {
                return fallbackInside;
            }
        }

        // Passe 2 : auto-claim propre en bordure de colonie
        if (isAutoClaimEnabled(colony)) {
            int maxChunks = GovernorConfig.SERVER_SPEC.isLoaded() ? GovernorConfig.SERVER.maxAutoClaimDistanceChunks.get() : 8;
            int expandR = Math.max(maxR, maxChunks * 16);
            return scanForSpot(colony, level, center, resolved, officer, Math.max(16, prefMinR), expandR, Math.max(step, 4), true, margin, isWarehouse ? 5 : 3);
        }
        return null;
    }

    private static PlacementCandidate scanForSpot(
            IColony colony,
            ServerLevel level,
            BlockPos center,
            ResolvedBlueprint resolved,
            Player officer,
            int minR,
            int maxR,
            int step,
            boolean allowClaim,
            int baseMargin,
            int maxSlope
    ) {
        String key = resolved.spec().canonicalKey();
        PlacementCandidate strict = scanScored(colony, level, center, resolved, officer, minR, maxR, step, allowClaim, key, true, baseMargin, maxSlope);
        if (strict != null) {
            return strict;
        }
        if ("lumberjack".equals(key)) {
            return scanScored(colony, level, center, resolved, officer, minR, maxR, step, allowClaim, key, false, baseMargin, maxSlope);
        }
        return null;
    }

    private static PlacementCandidate scanScored(
            IColony colony,
            ServerLevel level,
            BlockPos center,
            ResolvedBlueprint resolved,
            Player officer,
            int minR,
            int maxR,
            int step,
            boolean allowClaim,
            String canonicalKey,
            boolean strictEnv,
            int baseMargin,
            int maxSlope
    ) {
        PlacementCandidate best = null;
        double bestScore = -Double.MAX_VALUE;
        int validFound = 0;
        int sampleLimit = "warehouse".equals(canonicalKey) ? 48 : 36;
        boolean newIsFarmLike = "farmer".equals(canonicalKey) || "plantation".equals(canonicalKey);

        for (int r = minR; r <= maxR; r += step) {
            for (int dx = -r; dx <= r; dx += step) {
                for (int dz = -r; dz <= r; dz += step) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) {
                        continue;
                    }
                    int x = center.getX() + dx;
                    int z = center.getZ() + dz;
                    BlockPos loadedCheck = new BlockPos(x, center.getY(), z);
                    if (!level.isLoaded(loadedCheck)) {
                        continue;
                    }
                    int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    BlockPos anchor = new BlockPos(x, y, z);

                    Tuple<BlockPos, BlockPos> corners = resolved.cornersAt(anchor);
                    BlockPos c1 = corners.getA();
                    BlockPos c2 = corners.getB();

                    boolean alreadyInside = isFootprintInsideColony(colony, level, anchor, c1, c2);
                    if (!alreadyInside) {
                        if (!allowClaim) {
                            continue;
                        }
                        if (!canSafelyClaimFootprint(colony, level, anchor, c1, c2)) {
                            continue;
                        }
                    }
                    if (!isFootprintClearOfBuildings(colony, c1, c2, baseMargin, newIsFarmLike)) {
                        continue;
                    }
                    if (!isFootprintFlatAndSolid(level, anchor, c1, c2, maxSlope)) {
                        continue;
                    }
                    if (!allowClaim && officer != null
                            && !colony.getServerBuildingManager().canPlaceAt(resolved.hutBlock(), anchor, officer)) {
                        continue;
                    }
                    if (!ColonyDistricts.meetsEnvironmentRequirement(level, anchor, canonicalKey, strictEnv)) {
                        continue;
                    }

                    double score = ColonyDistricts.scoreCandidate(colony, level, anchor, corners, canonicalKey, !alreadyInside);
                    if (score > bestScore) {
                        bestScore = score;
                        best = new PlacementCandidate(anchor, !alreadyInside, corners);
                    }
                    validFound++;
                    if (validFound >= sampleLimit) {
                        return best;
                    }
                }
            }
        }
        return best;
    }

    private static boolean canSafelyClaimFootprint(IColony colony, ServerLevel level, BlockPos anchor, BlockPos c1, BlockPos c2) {
        var manager = IMinecoloniesAPI.getInstance().getColonyManager();
        if (manager == null) {
            return false;
        }
        int minX = Math.min(c1.getX(), c2.getX());
        int maxX = Math.max(c1.getX(), c2.getX());
        int minZ = Math.min(c1.getZ(), c2.getZ());
        int maxZ = Math.max(c1.getZ(), c2.getZ());
        int y = anchor.getY();

        BlockPos[] points = {
                anchor,
                new BlockPos(minX, y, minZ),
                new BlockPos(maxX, y, minZ),
                new BlockPos(minX, y, maxZ),
                new BlockPos(maxX, y, maxZ)
        };
        for (BlockPos p : points) {
            IColony owner = manager.getIColony(level, p);
            if (owner != null && owner.getID() != colony.getID()) {
                return false;
            }
        }
        try {
            return ChunkDataHelper.canClaimChunksInRange(level, anchor, 1);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean isFootprintInsideColony(IColony colony, ServerLevel level, BlockPos anchor, BlockPos c1, BlockPos c2) {
        int minX = Math.min(c1.getX(), c2.getX());
        int maxX = Math.max(c1.getX(), c2.getX());
        int minZ = Math.min(c1.getZ(), c2.getZ());
        int maxZ = Math.max(c1.getZ(), c2.getZ());
        int y = anchor.getY();

        return colony.isCoordInColony(level, anchor)
                && colony.isCoordInColony(level, new BlockPos(minX, y, minZ))
                && colony.isCoordInColony(level, new BlockPos(maxX, y, minZ))
                && colony.isCoordInColony(level, new BlockPos(minX, y, maxZ))
                && colony.isCoordInColony(level, new BlockPos(maxX, y, maxZ));
    }

    /** Verification stricte mur-a-mur contre tous les batiments existants (L0 inclus, HdV et Fermes elargis). */
    private static boolean isFootprintClearOfBuildings(IColony colony, BlockPos c1, BlockPos c2, int baseMargin, boolean newIsFarmLike) {
        int rawMinX = Math.min(c1.getX(), c2.getX());
        int rawMaxX = Math.max(c1.getX(), c2.getX());
        int rawMinZ = Math.min(c1.getZ(), c2.getZ());
        int rawMaxZ = Math.max(c1.getZ(), c2.getZ());

        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null) {
                continue;
            }
            int bMinX, bMaxX, bMinZ, bMaxZ;
            Tuple<BlockPos, BlockPos> corners = b.getCorners();
            if (corners == null || corners.getA() == null || corners.getB() == null
                    || corners.getA().equals(BlockPos.ZERO) || corners.getB().equals(BlockPos.ZERO)) {
                AbstractTileEntityColonyBuilding te = b.getTileEntity();
                corners = te != null ? te.getSchematicCorners() : null;
            }

            if (corners != null && corners.getA() != null && corners.getB() != null
                    && !corners.getA().equals(BlockPos.ZERO) && !corners.getB().equals(BlockPos.ZERO)) {
                bMinX = Math.min(corners.getA().getX(), corners.getB().getX());
                bMaxX = Math.max(corners.getA().getX(), corners.getB().getX());
                bMinZ = Math.min(corners.getA().getZ(), corners.getB().getZ());
                bMaxZ = Math.max(corners.getA().getZ(), corners.getB().getZ());
            } else {
                BlockPos bp = b.getPosition();
                int half = b instanceof ITownHall ? 18 : 11;
                bMinX = bp.getX() - half;
                bMaxX = bp.getX() + half;
                bMinZ = bp.getZ() - half;
                bMaxZ = bp.getZ() + half;
            }

            String otherSch = b.getSchematicName() != null ? b.getSchematicName().toLowerCase(Locale.ROOT) : "";
            boolean otherFarmLike = otherSch.contains("farm") || otherSch.contains("plantation");
            int requiredMargin = baseMargin;
            if (newIsFarmLike || otherFarmLike) {
                requiredMargin = Math.max(requiredMargin, FARM_CLEARANCE_MARGIN);
            } else if (b instanceof ITownHall) {
                requiredMargin = Math.max(requiredMargin, TOWNHALL_CLEARANCE_MARGIN);
            }

            boolean overlapX = (rawMinX - requiredMargin) <= bMaxX && (rawMaxX + requiredMargin) >= bMinX;
            boolean overlapZ = (rawMinZ - requiredMargin) <= bMaxZ && (rawMaxZ + requiredMargin) >= bMinZ;
            if (overlapX && overlapZ) {
                return false;
            }
        }
        return true;
    }

    private static boolean isFootprintFlatAndSolid(ServerLevel level, BlockPos anchor, BlockPos c1, BlockPos c2, int maxSlope) {
        if (!level.isLoaded(anchor)) {
            return false;
        }
        BlockState ground = level.getBlockState(anchor.below());
        if (!ground.isSolid() || !ground.getFluidState().isEmpty()) {
            return false;
        }
        if (!level.getBlockState(anchor).canBeReplaced() || !level.getBlockState(anchor.above()).canBeReplaced()) {
            return false;
        }

        int minX = Math.min(c1.getX(), c2.getX());
        int maxX = Math.max(c1.getX(), c2.getX());
        int minZ = Math.min(c1.getZ(), c2.getZ());
        int maxZ = Math.max(c1.getZ(), c2.getZ());
        int stepX = Math.max(3, (maxX - minX) / 3);
        int stepZ = Math.max(3, (maxZ - minZ) / 3);

        int minY = anchor.getY();
        int maxY = anchor.getY();

        for (int x = minX; x <= maxX; x += stepX) {
            for (int z = minZ; z <= maxZ; z += stepZ) {
                int hy = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                BlockPos sample = new BlockPos(x, hy - 1, z);
                if (!level.isLoaded(sample)) {
                    return false;
                }
                BlockState state = level.getBlockState(sample);
                if (!state.isSolid() || !state.getFluidState().isEmpty()) {
                    return false;
                }
                minY = Math.min(minY, hy);
                maxY = Math.max(maxY, hy);
                if (maxY - minY > maxSlope) {
                    return false;
                }
            }
        }
        return true;
    }

    public static int placeBlueprintHut(IColony colony, ResolvedBlueprint resolved, BlockPos pos) {
        Tuple<BlockPos, BlockPos> corners = resolved != null ? resolved.cornersAt(pos) : new Tuple<>(pos, pos);
        return placeBlueprintHut(colony, resolved, new PlacementCandidate(pos, false, corners));
    }

    public static int placeBlueprintHut(IColony colony, ResolvedBlueprint resolved, PlacementCandidate candidate) {
        if (candidate == null) {
            return 0;
        }
        BlockPos pos = candidate.anchor();
        if (resolved == null || resolved.packMeta() == null
                || resolved.blueprintPath() == null || !resolved.blueprintPath().endsWith(".blueprint")) {
            return 0;
        }
        if (!isUnlockedByResearch(colony, resolved.hutBlock())) {
            return 0;
        }
        Level rawWorld = colony.getWorld();
        if (!(rawWorld instanceof ServerLevel level) || !level.isLoaded(pos)) {
            return 0;
        }
        if (!level.getBlockState(pos).canBeReplaced()) {
            return 0;
        }
        if (candidate.requiresClaim()) {
            if (!canSafelyClaimFootprint(colony, level, pos, candidate.corners().getA(), candidate.corners().getB())) {
                return 0;
            }
            try {
                ChunkDataHelper.claimBuildingChunks(colony, true, pos, 0, candidate.corners());
                if (!colony.isCoordInColony(level, pos)) {
                    ChunkDataHelper.claimColonyChunks(level, true, colony.getID(), pos);
                }
                NotificationInbox.push(colony, "claim:" + pos.asLong(), Component.translatable(
                        "com.colonygovernor.msg.chunk_claimed",
                        colony.getName(), resolved.realBlockName(), pos.getX(), pos.getY(), pos.getZ()
                ));
            } catch (RuntimeException e) {
                ColonyGovernorMod.LOGGER.warn("[Colony Governor] Chunk claim failed around {}", pos, e);
                return 0;
            }
        }
        if (!GovernorTools.consumeItem(colony, resolved.hutBlock().asItem(), 1)) {
            return 0;
        }

        boolean placed = level.setBlock(pos, resolved.hutBlock().defaultBlockState(), 3);
        if (!placed) {
            GovernorTools.depositItem(colony, new ItemStack(resolved.hutBlock().asItem(), 1));
            return 0;
        }

        IBuilding building = null;
        try {
            if (level.getBlockEntity(pos) instanceof AbstractTileEntityColonyBuilding te) {
                Tuple<BlockPos, BlockPos> corners = resolved.cornersAt(pos);
                te.setStructurePack(resolved.packMeta());
                te.setBlueprintPath(resolved.blueprintPath());
                te.setSchematicName(resolved.spec().canonicalKey());
                te.setMirror(false);
                te.setSchematicCorners(corners.getA(), corners.getB());
                te.setChanged();

                building = colony.getServerBuildingManager().addNewBuilding(te, level);
                if (building != null) {
                    building.setStructurePack(resolved.packMeta().getName());
                    building.setBlueprintPath(resolved.blueprintPath());
                    building.setIsMirrored(false);
                    building.setCorners(corners.getA(), corners.getB());
                    building.calculateCorners();
                    building.markDirty();

                    int woRes = ColonyFacade.requestBuildingUpgrade(colony, pos);
                    if (woRes > 0) {
                        return 1;
                    }
                }
            }
        } catch (RuntimeException e) {
            ColonyGovernorMod.LOGGER.error("[Colony Governor] Blueprint placement failed for {} at {}", resolved.blueprintPath(), pos, e);
        }

        if (building != null) {
            colony.getServerBuildingManager().removeBuilding(building, collectSubscribers(colony));
        }
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
        GovernorTools.depositItem(colony, new ItemStack(resolved.hutBlock().asItem(), 1));
        return 0;
    }
}
