package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.ITownHall;
import com.minecolonies.api.tileentities.AbstractTileEntityColonyBuilding;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.GovernorSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Tuple;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Constructeur automatique de chemins en terre battue (Blocks.DIRT_PATH) - v1.6.4 :
 * - Multi-entrees : teste jusqu'a 3 portes/perimetres par batiment (plus de blocage sur une seule porte).
 * - A* en 2 passes :
 *   * Passe 1 (esthetique) : pentes douces (dy<=1), passerelles bois <=6 blocs, contourne les emprises
 *     et penalise les champs/cultures.
 *   * Passe 2 (repli robuste) : pentes dy<=2, passerelles <=8 blocs, autorise la traversee a ciel ouvert
 *     de pelouses/chemins dans les coins de schematics sans jamais modifier les murs/interieurs d'autres batiments.
 * - Bouton manuel "Tracer Routes" : efface done + retries pour toujours retracer/elargir les chemins.
 * - Diagnostics A* detailles en cas d'echec (noeuds explores, distance restante, cause dominante).
 */
public final class RoadBuilder {

    private static final int MAX_NODES = 10000;
    private static final int BOX_MARGIN = 48;
    private static final double HEURISTIC_WEIGHT = 1.2;
    private static final long FAIL_RETRY_TICKS = 20L * 60L;
    private static final long UNLOADED_RETRY_TICKS = 20L * 20L;
    private static final int MAX_STEP_CHECKS_PER_CYCLE = 4;
    private static final int MAX_TARGET_CANDIDATES = 3;
    private static final int MAX_ENTRANCE_CANDIDATES = 3;
    private static final int STRICT_BRIDGE_SPAN = 6;
    private static final int RELAXED_BRIDGE_SPAN = 8;
    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    private static final Map<String, Boolean> AUTO_PATHS_ENABLED = new ConcurrentHashMap<>();
    private static final Map<String, Integer> PATH_WIDTH_OVERRIDES = new ConcurrentHashMap<>();
    private static final Map<String, Map<Long, Integer>> CONNECTED_LEVELS = new ConcurrentHashMap<>();
    private static final Map<String, Map<Long, RetryEntry>> RETRY_AFTER = new ConcurrentHashMap<>();

    private record RetryEntry(int level, long retryAtTick) {
    }

    private record Node(int x, int z, int y, double g, double f) {
    }

    private record EntranceResult(BlockPos anchor, Set<Long> apronXZ, BlockPos doorPos, Direction outDir) {
    }

    private record ConnectOutcome(boolean connected, int placed, boolean transientUnloaded, String reason) {
    }

    private record TargetCandidate(IBuilding building, double score) {
    }

    private record DoorCandidate(EntranceResult entrance, double score) {
    }

    private record PathResult(List<BlockPos> nodes, Set<Long> bridgeTiles) {
    }

    private static final class AStarDiag {
        int expanded = 0;
        int closestDist = Integer.MAX_VALUE;
        BlockPos closestPos = null;
        int blockedRawBox = 0;
        int blockedBorder = 0;
        int blockedSlope = 0;
        int blockedWater = 0;
        int blockedUnloaded = 0;

        String format() {
            return "exp=" + expanded + ",minD=" + (closestDist == Integer.MAX_VALUE ? "?" : closestDist)
                    + (closestPos != null ? "@" + closestPos.toShortString() : "")
                    + ",blk[raw=" + blockedRawBox + ",border=" + blockedBorder
                    + ",slope=" + blockedSlope + ",water=" + blockedWater + ",unld=" + blockedUnloaded + "]";
        }
    }

    private RoadBuilder() {
    }

    public static boolean isAutoPathsEnabled(IColony colony) {
        boolean def = !GovernorConfig.SERVER_SPEC.isLoaded() || GovernorConfig.SERVER.autoBuildPaths.get();
        return AUTO_PATHS_ENABLED.getOrDefault(ColonyFacade.keyOf(colony), def);
    }

    public static void setAutoPathsEnabled(IColony colony, boolean enabled) {
        AUTO_PATHS_ENABLED.put(ColonyFacade.keyOf(colony), enabled);
    }

    public static boolean toggleAutoPaths(IColony colony) {
        String key = ColonyFacade.keyOf(colony);
        boolean next = !isAutoPathsEnabled(colony);
        AUTO_PATHS_ENABLED.put(key, next);
        GovernorSavedData.saveColonySettings(colony);
        return next;
    }

    public static int getPathWidth(IColony colony) {
        int def = GovernorConfig.SERVER_SPEC.isLoaded() ? GovernorConfig.SERVER.pathWidth.get() : 2;
        if (colony == null) {
            return Math.max(1, Math.min(3, def));
        }
        int val = PATH_WIDTH_OVERRIDES.getOrDefault(ColonyFacade.keyOf(colony), def);
        return Math.max(1, Math.min(3, val));
    }

    public static void setPathWidth(IColony colony, int width) {
        if (colony == null) {
            return;
        }
        PATH_WIDTH_OVERRIDES.put(ColonyFacade.keyOf(colony), Math.max(1, Math.min(3, width)));
    }

    public static int cyclePathWidth(IColony colony) {
        int cur = getPathWidth(colony);
        int next = (cur >= 3) ? 1 : (cur + 1);
        setPathWidth(colony, next);
        GovernorSavedData.saveColonySettings(colony);
        return next;
    }

    public static void resetAll() {
        AUTO_PATHS_ENABLED.clear();
        PATH_WIDTH_OVERRIDES.clear();
        CONNECTED_LEVELS.clear();
        RETRY_AFTER.clear();
    }

    private static boolean isReadyForRoad(IColony colony, IBuilding b) {
        if (b == null || b instanceof ITownHall) {
            return false;
        }
        if (!ColonyFacade.isBuiltAndActive(b)) {
            return false;
        }
        return !ColonyFacade.hasWorkOrderFor(colony, b.getPosition());
    }

    /** Connecte progressivement un batiment L1+ termine (ou nouvellement ameliore) par cycle. */
    public static int stepAutoConnect(IColony colony) {
        if (!isAutoPathsEnabled(colony) || !(colony.getWorld() instanceof ServerLevel level)) {
            return 0;
        }
        String colKey = ColonyFacade.keyOf(colony);
        Map<Long, Integer> done = CONNECTED_LEVELS.computeIfAbsent(colKey, k -> new ConcurrentHashMap<>());
        Map<Long, RetryEntry> retries = RETRY_AFTER.computeIfAbsent(colKey, k -> new ConcurrentHashMap<>());
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null) {
            return 0;
        }
        done.put(th.getPosition().asLong(), Math.max(1, th.getBuildingLevel()));
        long now = ColonyFacade.gameTime(colony);

        int checks = 0;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!isReadyForRoad(colony, b)) {
                continue;
            }
            long key = b.getPosition().asLong();
            int curLvl = Math.max(1, b.getBuildingLevel());
            Integer prevLvl = done.get(key);
            if (prevLvl != null && prevLvl >= curLvl) {
                continue;
            }
            RetryEntry retry = retries.get(key);
            if (retry != null && retry.level() == curLvl && now < retry.retryAtTick()) {
                continue;
            }

            checks++;
            ConnectOutcome outcome = connectBuildingInternal(colony, level, b.getPosition(), done);
            if (outcome.connected()) {
                done.put(key, curLvl);
                retries.remove(key);
                if (outcome.placed() > 0) {
                    ColonyGovernorMod.LOGGER.info(
                            "[Colony Governor] Auto-road laid for {} (L{}) at {}: {} path blocks.",
                            b.getSchematicName(), curLvl, b.getPosition().toShortString(), outcome.placed());
                    NotificationInbox.push(colony, "roads:auto:" + key + ":" + curLvl, Component.translatable(
                            "com.colonygovernor.msg.road_built", colony.getName(), outcome.placed()));
                    return outcome.placed();
                }
            } else {
                long delay = outcome.transientUnloaded() ? UNLOADED_RETRY_TICKS : FAIL_RETRY_TICKS;
                retries.put(key, new RetryEntry(curLvl, now + delay));
                if (!outcome.transientUnloaded()) {
                    ColonyGovernorMod.LOGGER.info(
                            "[Colony Governor] Road deferred for {} (L{}) at {}: {}",
                            b.getSchematicName(), curLvl, b.getPosition().toShortString(), outcome.reason());
                }
            }

            if (checks >= MAX_STEP_CHECKS_PER_CYCLE) {
                break;
            }
        }
        return 0;
    }

    /** Force une repasse complete sur tous les batiments L1+ (reinitialise done + retries pour retracer/elargir). */
    public static int connectAllNow(IColony colony) {
        if (!(colony.getWorld() instanceof ServerLevel level)) {
            return 0;
        }
        String colKey = ColonyFacade.keyOf(colony);
        Map<Long, Integer> done = CONNECTED_LEVELS.computeIfAbsent(colKey, k -> new ConcurrentHashMap<>());
        Map<Long, RetryEntry> retries = RETRY_AFTER.computeIfAbsent(colKey, k -> new ConcurrentHashMap<>());
        done.clear();
        retries.clear();

        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null) {
            return 0;
        }
        done.put(th.getPosition().asLong(), Math.max(1, th.getBuildingLevel()));

        int totalPlaced = 0;
        int laidRoutes = 0;
        int attempts = 0;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!isReadyForRoad(colony, b)) {
                continue;
            }
            attempts++;
            long key = b.getPosition().asLong();
            int curLvl = Math.max(1, b.getBuildingLevel());
            ConnectOutcome outcome = connectBuildingInternal(colony, level, b.getPosition(), done);
            if (outcome.connected()) {
                done.put(key, curLvl);
                if (outcome.placed() > 0) {
                    totalPlaced += outcome.placed();
                    laidRoutes++;
                }
            } else if (!outcome.transientUnloaded()) {
                ColonyGovernorMod.LOGGER.info(
                        "[Colony Governor] Manual road skipped for {} (L{}) at {}: {}",
                        b.getSchematicName(), curLvl, b.getPosition().toShortString(), outcome.reason());
            }
            if (laidRoutes >= 16 || attempts >= 48) {
                break;
            }
        }
        if (totalPlaced > 0) {
            NotificationInbox.push(colony, "roads:built:" + ColonyFacade.gameTime(colony), Component.translatable(
                    "com.colonygovernor.msg.road_built", colony.getName(), totalPlaced
            ));
        }
        return totalPlaced;
    }

    public static int connectBuilding(IColony colony, ServerLevel level, BlockPos targetPos) {
        if (colony == null || level == null || targetPos == null) {
            return 0;
        }
        String colKey = ColonyFacade.keyOf(colony);
        Map<Long, Integer> done = CONNECTED_LEVELS.computeIfAbsent(colKey, k -> new ConcurrentHashMap<>());
        ConnectOutcome outcome = connectBuildingInternal(colony, level, targetPos, done);
        if (outcome.connected()) {
            IBuilding src = colony.getServerBuildingManager().getBuildings().get(targetPos);
            if (src != null) {
                done.put(targetPos.asLong(), Math.max(1, src.getBuildingLevel()));
                Map<Long, RetryEntry> retries = RETRY_AFTER.get(colKey);
                if (retries != null) {
                    retries.remove(targetPos.asLong());
                }
            }
        }
        return Math.max(0, outcome.placed());
    }

    private static ConnectOutcome connectBuildingInternal(
            IColony colony,
            ServerLevel level,
            BlockPos targetPos,
            Map<Long, Integer> done
    ) {
        if (colony == null || level == null || targetPos == null) {
            return new ConnectOutcome(false, 0, false, "invalid input");
        }
        if (!level.isLoaded(targetPos)) {
            return new ConnectOutcome(false, 0, true, "source chunk unloaded");
        }
        IBuilding srcBuilding = colony.getServerBuildingManager().getBuildings().get(targetPos);
        List<TargetCandidate> targets = findTargetCandidates(colony, targetPos, done);
        if (targets.isEmpty()) {
            return new ConnectOutcome(false, 0, false, "no target building found");
        }

        List<int[]> rawBoxes = new ArrayList<>();
        List<int[]> paddedBoxes = new ArrayList<>();
        collectBuildingBoxes(colony, rawBoxes, paddedBoxes);

        boolean anyUnloaded = false;
        String lastReason = "no A* path found";

        for (TargetCandidate tc : targets) {
            IBuilding dstBuilding = tc.building();
            BlockPos dstPos = dstBuilding.getPosition();
            if (!level.isLoaded(dstPos)) {
                anyUnloaded = true;
                lastReason = "target chunk unloaded";
                continue;
            }
            if (dstPos.distSqr(targetPos) < 25.0) {
                return new ConnectOutcome(true, 0, false, null);
            }

            List<EntranceResult> srcEntries = findBuildingEntrances(colony, level, srcBuilding, targetPos, dstPos, rawBoxes);
            List<EntranceResult> dstEntries = findBuildingEntrances(colony, level, dstBuilding, dstPos, targetPos, rawBoxes);
            if (srcEntries.isEmpty() || dstEntries.isEmpty()) {
                lastReason = "entrance not resolved inside colony bounds";
                continue;
            }

            for (int pass = 0; pass < 2; pass++) {
                boolean relaxed = (pass == 1);
                for (EntranceResult srcEntry : srcEntries) {
                    for (EntranceResult dstEntry : dstEntries) {
                        Set<Long> allowedApron = new HashSet<>(srcEntry.apronXZ());
                        allowedApron.addAll(dstEntry.apronXZ());

                        if (manhattan(srcEntry.anchor().getX(), srcEntry.anchor().getZ(),
                                dstEntry.anchor().getX(), dstEntry.anchor().getZ()) <= 3) {
                            int changed = carveAprons(colony, level, srcEntry, dstEntry, rawBoxes);
                            return new ConnectOutcome(true, changed, false, null);
                        }

                        AStarDiag diag = new AStarDiag();
                        PathResult pathRes = findPathAStar(
                                colony, level, srcEntry.anchor(), dstEntry.anchor(),
                                rawBoxes, paddedBoxes, allowedApron, relaxed, diag);
                        List<BlockPos> path = pathRes.nodes();
                        Set<Long> bridgeTiles = pathRes.bridgeTiles();
                        int spanLimit = relaxed ? RELAXED_BRIDGE_SPAN : STRICT_BRIDGE_SPAN;
                        if (!path.isEmpty()) {
                            int changed = carveAprons(colony, level, srcEntry, dstEntry, rawBoxes);
                            int width = getPathWidth(colony);
                            for (int i = 0; i < path.size(); i++) {
                                BlockPos p = path.get(i);
                                boolean isEndpoint = (i <= 1) || (i >= path.size() - 2);
                                boolean centerIsBridge = bridgeTiles.contains(packXZ(p.getX(), p.getZ()));
                                int travelDx = 0;
                                int travelDz = 0;
                                if (i + 1 < path.size()) {
                                    travelDx = path.get(i + 1).getX() - p.getX();
                                    travelDz = path.get(i + 1).getZ() - p.getZ();
                                }
                                changed += carveDirtPathAtY(colony, level, p.getX(), p.getZ(), p.getY(),
                                        rawBoxes, isEndpoint ? allowedApron : Set.of(),
                                        relaxed, centerIsBridge, bridgeTiles, travelDx, travelDz, spanLimit);
                                if (width >= 2 && i + 1 < path.size()) {
                                    int px = -travelDz;
                                    int pz = travelDx;
                                    changed += carveDirtPathAtY(colony, level, p.getX() + px, p.getZ() + pz, p.getY(),
                                            rawBoxes, Set.of(),
                                            false, centerIsBridge, bridgeTiles, travelDx, travelDz, spanLimit);
                                    if (width >= 3) {
                                        changed += carveDirtPathAtY(colony, level, p.getX() - px, p.getZ() - pz, p.getY(),
                                                rawBoxes, Set.of(),
                                                false, centerIsBridge, bridgeTiles, travelDx, travelDz, spanLimit);
                                    }
                                }
                            }
                            return new ConnectOutcome(true, changed, false, null);
                        }
                        lastReason = "A* blocked (" + (relaxed ? "relaxed" : "strict") + ") "
                                + srcEntry.anchor().toShortString() + " -> " + dstEntry.anchor().toShortString()
                                + " [" + diag.format() + "]";
                    }
                }
            }
        }

        return new ConnectOutcome(false, 0, anyUnloaded, lastReason);
    }

    private static int carveAprons(IColony colony, ServerLevel level, EntranceResult src, EntranceResult dst, List<int[]> rawBoxes) {
        int changed = 0;
        for (long xz : src.apronXZ()) {
            changed += carveDirtPathAtY(colony, level, unpackX(xz), unpackZ(xz), src.anchor().getY(),
                    rawBoxes, src.apronXZ(), false, false, Set.of(), 0, 0, STRICT_BRIDGE_SPAN);
        }
        for (long xz : dst.apronXZ()) {
            changed += carveDirtPathAtY(colony, level, unpackX(xz), unpackZ(xz), dst.anchor().getY(),
                    rawBoxes, dst.apronXZ(), false, false, Set.of(), 0, 0, STRICT_BRIDGE_SPAN);
        }
        return changed;
    }

    private static List<EntranceResult> findBuildingEntrances(
            IColony colony,
            ServerLevel level,
            IBuilding building,
            BlockPos hutPos,
            BlockPos toward,
            List<int[]> rawBoxes
    ) {
        int[] box = buildingBox(building);
        int minX = box != null ? box[0] : hutPos.getX() - 3;
        int maxX = box != null ? box[1] : hutPos.getX() + 3;
        int minZ = box != null ? box[2] : hutPos.getZ() - 3;
        int maxZ = box != null ? box[3] : hutPos.getZ() + 3;

        int baseY = hutPos.getY();
        int yLow = Math.max(level.getMinBuildHeight() + 1, baseY - 3);
        int yHigh = Math.min(level.getMaxBuildHeight() - 1, baseY + 4);

        List<DoorCandidate> doors = new ArrayList<>();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                int edgeDist = Math.min(Math.min(x - minX, maxX - x), Math.min(z - minZ, maxZ - z));
                if (edgeDist > 6) {
                    continue;
                }
                for (int y = yLow; y <= yHigh; y++) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (!level.isLoaded(p)) {
                        continue;
                    }
                    BlockState st = level.getBlockState(p);
                    boolean isDoor = st.is(BlockTags.DOORS);
                    boolean isGate = st.is(BlockTags.FENCE_GATES);
                    if (!isDoor && !isGate) {
                        continue;
                    }
                    if (isDoor && st.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                            && st.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) != DoubleBlockHalf.LOWER) {
                        continue;
                    }
                    if (!st.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                        continue;
                    }

                    Direction facing = st.getValue(BlockStateProperties.HORIZONTAL_FACING);
                    for (Direction outDir : new Direction[]{facing, facing.getOpposite()}) {
                        DoorCandidate cand = evaluateDoorCandidate(
                                colony, level, p, outDir, minX, maxX, minZ, maxZ, baseY, toward, isGate, rawBoxes);
                        if (cand != null) {
                            doors.add(cand);
                        }
                    }
                }
            }
        }
        doors.sort((a, b) -> Double.compare(b.score(), a.score()));

        List<EntranceResult> out = new ArrayList<>();
        Set<Long> usedAnchors = new HashSet<>();
        for (DoorCandidate dc : doors) {
            if (out.size() >= MAX_ENTRANCE_CANDIDATES - 1) break;
            long ak = packXZ(dc.entrance().anchor().getX(), dc.entrance().anchor().getZ());
            if (usedAnchors.add(ak)) {
                out.add(dc.entrance());
            }
        }

        BlockState hutState = level.getBlockState(hutPos);
        if (out.size() < MAX_ENTRANCE_CANDIDATES && hutState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            Direction facing = hutState.getValue(BlockStateProperties.HORIZONTAL_FACING);
            BlockPos edgeStart = edgePointAlongDirection(hutPos, facing, minX, maxX, minZ, maxZ);
            EntranceResult res = marchOutToSoil(colony, level, edgeStart, facing, baseY, null, minX, maxX, minZ, maxZ, false);
            if (res != null && usedAnchors.add(packXZ(res.anchor().getX(), res.anchor().getZ()))) {
                out.add(res);
            }
        }

        int cx = Math.max(minX, Math.min(maxX, toward.getX()));
        int cz = Math.max(minZ, Math.min(maxZ, toward.getZ()));
        Direction outDir = outwardDirectionFromEdge(cx, cz, minX, maxX, minZ, maxZ);
        BlockPos edgeStart = new BlockPos(cx, baseY, cz);
        EntranceResult perim = marchOutToSoil(colony, level, edgeStart, outDir, baseY, null, minX, maxX, minZ, maxZ, false);
        if (perim != null && usedAnchors.add(packXZ(perim.anchor().getX(), perim.anchor().getZ()))) {
            out.add(perim);
        }

        if (out.isEmpty()) {
            BlockPos outside = projectOutsideBox(cx, cz, minX, maxX, minZ, maxZ, 2);
            BlockPos ground = snapToGroundInColony(colony, level, outside.getX(), outside.getZ(), baseY);
            if (ground != null) {
                Set<Long> apron = new HashSet<>();
                apron.add(packXZ(ground.getX(), ground.getZ()));
                out.add(new EntranceResult(ground, apron, edgeStart, outDir));
            }
        }
        return out;
    }

    private static DoorCandidate evaluateDoorCandidate(
            IColony colony,
            ServerLevel level,
            BlockPos doorPos,
            Direction outDir,
            int minX,
            int maxX,
            int minZ,
            int maxZ,
            int baseY,
            BlockPos toward,
            boolean isGate,
            List<int[]> rawBoxes
    ) {
        Direction inDir = outDir.getOpposite();
        BlockPos in1 = doorPos.relative(inDir);
        BlockPos out1 = doorPos.relative(outDir);
        if (!level.isLoaded(in1) || !level.isLoaded(out1)) {
            return null;
        }

        Integer step1Y = findWalkableGroundNearY(level, out1.getX(), out1.getZ(), doorPos.getY(), 3, 1);
        if (step1Y == null) {
            return null;
        }

        boolean inInsideBox = isInsideBox(in1.getX(), in1.getZ(), minX, maxX, minZ, maxZ);
        if (!inInsideBox && !isGate) {
            return null;
        }
        boolean inHasRoof = hasBuildingRoofAbove(level, in1.getX(), doorPos.getY(), in1.getZ());
        BlockPos partnerDoor = findDoubleDoorPartner(level, doorPos, outDir, isGate);

        EntranceResult res = marchOutToSoil(
                colony, level, doorPos, outDir, step1Y, partnerDoor, minX, maxX, minZ, maxZ, true);
        if (res == null) {
            return null;
        }

        BlockPos anchor = res.anchor();
        boolean anchorOutsideBox = !isInsideBox(anchor.getX(), anchor.getZ(), minX, maxX, minZ, maxZ);
        boolean anchorOpenAir = !hasBuildingRoofAbove(level, anchor.getX(), anchor.getY(), anchor.getZ());

        if (!anchorOutsideBox && !anchorOpenAir) {
            return null;
        }
        if (!isGate && !anchorOutsideBox && !inHasRoof) {
            return null;
        }

        double score = 50.0;
        if (!isGate) score += 10.0;
        if (inHasRoof && !isGate) score += 14.0;
        if (partnerDoor != null) score += 20.0;
        if (anchorOutsideBox) score += 14.0;
        if (anchorOpenAir) score += 10.0;
        if (hasPorchDetailNear(level, doorPos, outDir, step1Y)) score += 18.0;
        score -= Math.abs(doorPos.getY() - baseY) * 10.0;

        double vx = toward.getX() - doorPos.getX();
        double vz = toward.getZ() - doorPos.getZ();
        double len = Math.hypot(vx, vz);
        if (len > 0.01) {
            double dot = (vx * outDir.getStepX() + vz * outDir.getStepZ()) / len;
            score += dot * 12.0;
        }
        int marchSteps = Math.abs(anchor.getX() - doorPos.getX()) + Math.abs(anchor.getZ() - doorPos.getZ());
        score -= Math.max(0, marchSteps - 2) * 3.0;
        score -= Math.sqrt(anchor.distSqr(toward)) * 0.2;

        for (int[] rb : rawBoxes) {
            if (isInsideBox(anchor.getX(), anchor.getZ(), rb[0], rb[1], rb[2], rb[3])
                    && !(rb[0] == minX && rb[1] == maxX && rb[2] == minZ && rb[3] == maxZ)) {
                score -= 25.0;
                break;
            }
        }
        return new DoorCandidate(res, score);
    }

    private static BlockPos findDoubleDoorPartner(ServerLevel level, BlockPos doorPos, Direction outDir, boolean isGate) {
        if (isGate) {
            return null;
        }
        Direction[] sides = {outDir.getClockWise(), outDir.getCounterClockWise()};
        for (Direction side : sides) {
            BlockPos np = doorPos.relative(side);
            if (!level.isLoaded(np)) continue;
            BlockState nst = level.getBlockState(np);
            if (nst.is(BlockTags.DOORS)
                    && (!nst.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                    || nst.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER)) {
                return np;
            }
        }
        return null;
    }

    private static EntranceResult marchOutToSoil(
            IColony colony,
            ServerLevel level,
            BlockPos startPos,
            Direction outDir,
            int initialY,
            BlockPos partnerDoor,
            int minX,
            int maxX,
            int minZ,
            int maxZ,
            boolean isDoorOrigin
    ) {
        int curY = initialY;
        Set<Long> apron = new HashSet<>();
        BlockPos bestAnchor = null;
        BlockPos lastValidWalkable = null;
        int maxSteps = isDoorOrigin ? 7 : 6;

        for (int step = 1; step <= maxSteps; step++) {
            int x = startPos.getX() + outDir.getStepX() * step;
            int z = startPos.getZ() + outDir.getStepZ() * step;
            BlockPos probe = new BlockPos(x, curY, z);
            if (!level.isLoaded(probe) || !colony.isCoordInColony(level, probe)) {
                break;
            }

            Integer ny = findWalkableGroundNearY(level, x, z, curY, 3, 2);
            if (ny == null) {
                break;
            }
            curY = ny;
            BlockPos walkPos = new BlockPos(x, ny, z);
            lastValidWalkable = walkPos;

            BlockState ground = level.getBlockState(walkPos.below());
            boolean convertible = isConvertibleSoil(ground.getBlock());
            boolean isPath = ground.getBlock() == Blocks.DIRT_PATH;
            boolean outsideBox = !isInsideBox(x, z, minX, maxX, minZ, maxZ);
            boolean openAir = !hasBuildingRoofAbove(level, x, ny, z);

            if (convertible) {
                apron.add(packXZ(x, z));
                if (partnerDoor != null) {
                    int px = partnerDoor.getX() + outDir.getStepX() * step;
                    int pz = partnerDoor.getZ() + outDir.getStepZ() * step;
                    BlockPos pProbe = new BlockPos(px, ny, pz);
                    if (level.isLoaded(pProbe) && colony.isCoordInColony(level, pProbe)) {
                        Integer pny = findWalkableGroundNearY(level, px, pz, ny, 2, 1);
                        if (pny != null && isConvertibleSoil(level.getBlockState(new BlockPos(px, pny - 1, pz)).getBlock())) {
                            apron.add(packXZ(px, pz));
                        }
                    }
                }
            }

            if ((convertible || isPath) && (outsideBox || openAir)) {
                bestAnchor = walkPos;
                break;
            }
        }

        if (bestAnchor != null) {
            return new EntranceResult(bestAnchor, apron, startPos, outDir);
        }
        if (lastValidWalkable != null) {
            boolean outside = !isInsideBox(lastValidWalkable.getX(), lastValidWalkable.getZ(), minX, maxX, minZ, maxZ);
            if (outside || !hasBuildingRoofAbove(level, lastValidWalkable.getX(), lastValidWalkable.getY(), lastValidWalkable.getZ())) {
                return new EntranceResult(lastValidWalkable, apron, startPos, outDir);
            }
        }
        return null;
    }

    private static boolean hasPorchDetailNear(ServerLevel level, BlockPos doorPos, Direction outDir, int step1Y) {
        BlockPos front1 = doorPos.relative(outDir);
        BlockPos frontFloor = new BlockPos(front1.getX(), step1Y - 1, front1.getZ());
        if (level.isLoaded(frontFloor)) {
            BlockState fSt = level.getBlockState(frontFloor);
            Block fb = fSt.getBlock();
            if (fSt.is(BlockTags.STAIRS) || fSt.is(BlockTags.SLABS)
                    || fb == Blocks.DIRT_PATH || fb == Blocks.COBBLESTONE
                    || fb == Blocks.STONE_BRICKS || fb == Blocks.GRAVEL) {
                return true;
            }
        }
        Direction[] sides = {outDir.getClockWise(), outDir.getCounterClockWise()};
        for (int dy = 1; dy <= 2; dy++) {
            if (isLightFixture(level, front1.above(dy))) return true;
            for (Direction s : sides) {
                if (isLightFixture(level, doorPos.relative(s).above(dy))
                        || isLightFixture(level, front1.relative(s).above(dy))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isLightFixture(ServerLevel level, BlockPos p) {
        if (!level.isLoaded(p)) return false;
        Block b = level.getBlockState(p).getBlock();
        return b == Blocks.TORCH || b == Blocks.WALL_TORCH
                || b == Blocks.LANTERN || b == Blocks.SOUL_LANTERN;
    }

    private static boolean hasBuildingRoofAbove(ServerLevel level, int x, int feetY, int z) {
        int maxY = Math.min(level.getMaxBuildHeight() - 1, feetY + 5);
        for (int y = feetY + 2; y <= maxY; y++) {
            BlockPos p = new BlockPos(x, y, z);
            if (!level.isLoaded(p)) {
                return false;
            }
            BlockState st = level.getBlockState(p);
            if (!st.isAir() && !st.canBeReplaced()
                    && !st.is(BlockTags.LEAVES) && !st.is(BlockTags.LOGS)
                    && !st.is(BlockTags.FENCES) && !st.is(BlockTags.WALLS)
                    && st.isSolid()) {
                return true;
            }
        }
        return false;
    }

    private static BlockPos edgePointAlongDirection(BlockPos hutPos, Direction facing, int minX, int maxX, int minZ, int maxZ) {
        return switch (facing) {
            case NORTH -> new BlockPos(hutPos.getX(), hutPos.getY(), minZ);
            case SOUTH -> new BlockPos(hutPos.getX(), hutPos.getY(), maxZ);
            case WEST -> new BlockPos(minX, hutPos.getY(), hutPos.getZ());
            default -> new BlockPos(maxX, hutPos.getY(), hutPos.getZ());
        };
    }

    private static Direction outwardDirectionFromEdge(int x, int z, int minX, int maxX, int minZ, int maxZ) {
        int dWest = Math.abs(x - minX);
        int dEast = Math.abs(maxX - x);
        int dNorth = Math.abs(z - minZ);
        int dSouth = Math.abs(maxZ - z);
        int m = Math.min(Math.min(dWest, dEast), Math.min(dNorth, dSouth));
        if (m == dNorth) return Direction.NORTH;
        if (m == dSouth) return Direction.SOUTH;
        if (m == dWest) return Direction.WEST;
        return Direction.EAST;
    }

    private static BlockPos projectOutsideBox(int x, int z, int minX, int maxX, int minZ, int maxZ, int margin) {
        int dWest = Math.abs(x - minX);
        int dEast = Math.abs(maxX - x);
        int dNorth = Math.abs(z - minZ);
        int dSouth = Math.abs(maxZ - z);
        int m = Math.min(Math.min(dWest, dEast), Math.min(dNorth, dSouth));
        if (m == dNorth) return new BlockPos(x, 64, minZ - margin);
        if (m == dSouth) return new BlockPos(x, 64, maxZ + margin);
        if (m == dWest) return new BlockPos(minX - margin, 64, z);
        return new BlockPos(maxX + margin, 64, z);
    }

    private static BlockPos snapToGroundInColony(IColony colony, ServerLevel level, int x, int z, int refY) {
        BlockPos probe = new BlockPos(x, refY, z);
        if (!level.isLoaded(probe) || !colony.isCoordInColony(level, probe)) {
            return null;
        }
        Integer ny = findWalkableGroundNearY(level, x, z, refY, 5, 3);
        if (ny != null) {
            return new BlockPos(x, ny, z);
        }
        int y = findGroundY(level, x, z);
        if (y <= level.getMinBuildHeight() + 1) {
            return null;
        }
        return new BlockPos(x, y, z);
    }

    private static List<TargetCandidate> findTargetCandidates(IColony colony, BlockPos from, Map<Long, Integer> done) {
        List<TargetCandidate> list = new ArrayList<>();
        ITownHall th = colony.getServerBuildingManager().getTownHall();

        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null || b.getPosition().equals(from)) {
                continue;
            }
            if (!ColonyFacade.isBuiltAndActive(b) && !(b instanceof ITownHall)) {
                continue;
            }
            double dist = Math.sqrt(b.getPosition().distSqr(from));
            boolean isConnected = (b instanceof ITownHall) || done.containsKey(b.getPosition().asLong());
            double score = isConnected ? dist : dist * 1.45;
            list.add(new TargetCandidate(b, score));
        }
        if (list.isEmpty() && th != null && !th.getPosition().equals(from)) {
            list.add(new TargetCandidate(th, 0.0));
        }
        list.sort(Comparator.comparingDouble(TargetCandidate::score));
        return list.size() > MAX_TARGET_CANDIDATES ? list.subList(0, MAX_TARGET_CANDIDATES) : list;
    }

    private static int[] buildingBox(IBuilding b) {
        if (b == null) return null;
        Tuple<BlockPos, BlockPos> corners = b.getCorners();
        if (corners == null || corners.getA() == null || corners.getB() == null
                || corners.getA().equals(BlockPos.ZERO) || corners.getB().equals(BlockPos.ZERO)) {
            AbstractTileEntityColonyBuilding te = b.getTileEntity();
            corners = te != null ? te.getSchematicCorners() : null;
        }
        if (corners != null && corners.getA() != null && corners.getB() != null
                && !corners.getA().equals(BlockPos.ZERO) && !corners.getB().equals(BlockPos.ZERO)) {
            int minX = Math.min(corners.getA().getX(), corners.getB().getX());
            int maxX = Math.max(corners.getA().getX(), corners.getB().getX());
            int minZ = Math.min(corners.getA().getZ(), corners.getB().getZ());
            int maxZ = Math.max(corners.getA().getZ(), corners.getB().getZ());
            return new int[]{minX, maxX, minZ, maxZ};
        }
        return null;
    }

    private static void collectBuildingBoxes(IColony colony, List<int[]> rawBoxes, List<int[]> paddedBoxes) {
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null) continue;
            int[] raw = buildingBox(b);
            if (raw != null) {
                rawBoxes.add(raw);
                paddedBoxes.add(new int[]{raw[0] - 1, raw[1] + 1, raw[2] - 1, raw[3] + 1});
            }
        }
    }

    private static boolean isInsideBox(int x, int z, int minX, int maxX, int minZ, int maxZ) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    private static boolean isInsideBoxes(int x, int z, List<int[]> boxes) {
        for (int[] box : boxes) {
            if (x >= box[0] && x <= box[1] && z >= box[2] && z <= box[3]) {
                return true;
            }
        }
        return false;
    }

    private static Integer findWalkableGroundNearY(ServerLevel level, int x, int z, int refY, int maxDrop, int maxRise) {
        int minY = level.getMinBuildHeight() + 2;
        int maxY = level.getMaxBuildHeight() - 3;
        if (isWalkableAt(level, x, refY, z, minY, maxY)) {
            return refY;
        }
        int limit = Math.max(maxDrop, maxRise);
        for (int d = 1; d <= limit; d++) {
            if (d <= maxRise && isWalkableAt(level, x, refY + d, z, minY, maxY)) {
                return refY + d;
            }
            if (d <= maxDrop && isWalkableAt(level, x, refY - d, z, minY, maxY)) {
                return refY - d;
            }
        }
        return null;
    }

    private static boolean isWalkableAt(ServerLevel level, int x, int feetY, int z, int minY, int maxY) {
        if (feetY < minY || feetY > maxY) {
            return false;
        }
        BlockState ground = level.getBlockState(new BlockPos(x, feetY - 1, z));
        if (!isSolidSupport(ground)) {
            return false;
        }
        BlockState feet = level.getBlockState(new BlockPos(x, feetY, z));
        if (!isPassableBody(feet)) {
            return false;
        }
        BlockState head = level.getBlockState(new BlockPos(x, feetY + 1, z));
        return isPassableBody(head);
    }

    private static boolean isPassableBody(BlockState st) {
        if (!st.getFluidState().isEmpty()) {
            return false;
        }
        return st.isAir()
                || st.canBeReplaced()
                || st.is(BlockTags.LEAVES)
                || st.is(BlockTags.FLOWERS)
                || st.is(BlockTags.SAPLINGS)
                || st.is(BlockTags.CROPS)
                || st.is(BlockTags.WOOL_CARPETS)
                || st.is(BlockTags.PRESSURE_PLATES)
                || st.is(BlockTags.SNOW)
                || st.is(BlockTags.DOORS)
                || st.is(BlockTags.FENCE_GATES);
    }

    private static boolean isSolidSupport(BlockState st) {
        if (st.isAir() || !st.getFluidState().isEmpty()) {
            return false;
        }
        if (st.is(BlockTags.LEAVES) || st.is(BlockTags.LOGS) || st.is(BlockTags.FLOWERS)
                || st.is(BlockTags.SAPLINGS) || st.is(BlockTags.CROPS)
                || st.is(BlockTags.WOOL_CARPETS) || st.is(BlockTags.PRESSURE_PLATES)
                || st.is(BlockTags.SNOW) || st.is(BlockTags.DOORS)
                || st.is(BlockTags.FENCE_GATES) || st.is(BlockTags.FENCES)
                || st.is(BlockTags.WALLS)) {
            return false;
        }
        return st.isSolid() || st.is(BlockTags.STAIRS) || st.is(BlockTags.SLABS);
    }

    private static int findGroundY(ServerLevel level, int x, int z) {
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        int minY = level.getMinBuildHeight() + 2;
        while (y > minY) {
            BlockState below = level.getBlockState(new BlockPos(x, y - 1, z));
            if (below.isAir() || below.is(BlockTags.LEAVES) || below.is(BlockTags.LOGS)
                    || below.canBeReplaced() || below.is(BlockTags.FLOWERS) || below.is(BlockTags.SAPLINGS)) {
                y--;
            } else {
                break;
            }
        }
        return y;
    }

    private static PathResult findPathAStar(
            IColony colony,
            ServerLevel level,
            BlockPos start,
            BlockPos goal,
            List<int[]> rawBoxes,
            List<int[]> paddedBoxes,
            Set<Long> allowedApron,
            boolean relaxed,
            AStarDiag diag
    ) {
        int minX = Math.min(start.getX(), goal.getX()) - BOX_MARGIN;
        int maxX = Math.max(start.getX(), goal.getX()) + BOX_MARGIN;
        int minZ = Math.min(start.getZ(), goal.getZ()) - BOX_MARGIN;
        int maxZ = Math.max(start.getZ(), goal.getZ()) + BOX_MARGIN;
        int bridgeSpanLimit = relaxed ? RELAXED_BRIDGE_SPAN : STRICT_BRIDGE_SPAN;

        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
        Map<Long, Double> gScore = new HashMap<>();
        Map<Long, Long> cameFrom = new HashMap<>();
        Map<Long, Integer> yAt = new HashMap<>();
        Set<Long> bridgeSet = new HashSet<>();
        Set<Long> closed = new HashSet<>();

        long startKey = packXZ(start.getX(), start.getZ());
        gScore.put(startKey, 0.0);
        yAt.put(startKey, start.getY());
        open.add(new Node(start.getX(), start.getZ(), start.getY(), 0.0,
                manhattan(start.getX(), start.getZ(), goal.getX(), goal.getZ()) * HEURISTIC_WEIGHT));

        long foundKey = -1L;

        while (!open.isEmpty() && diag.expanded < MAX_NODES) {
            Node cur = open.poll();
            long curKey = packXZ(cur.x(), cur.z());
            if (!closed.add(curKey)) {
                continue;
            }
            diag.expanded++;
            int distGoal = manhattan(cur.x(), cur.z(), goal.getX(), goal.getZ());
            if (distGoal < diag.closestDist) {
                diag.closestDist = distGoal;
                diag.closestPos = new BlockPos(cur.x(), cur.y(), cur.z());
            }

            if (distGoal <= 1 && Math.abs(cur.y() - goal.getY()) <= (relaxed ? 3 : 2)) {
                foundKey = curKey;
                break;
            }

            for (int[] d : DIRS) {
                int nx = cur.x() + d[0];
                int nz = cur.z() + d[1];
                if (nx < minX || nx > maxX || nz < minZ || nz > maxZ) {
                    continue;
                }
                long nKey = packXZ(nx, nz);
                if (closed.contains(nKey)) {
                    continue;
                }

                boolean inApron = allowedApron.contains(nKey);
                boolean inRaw = isInsideBoxes(nx, nz, rawBoxes);
                if (inRaw && !inApron && !relaxed) {
                    diag.blockedRawBox++;
                    continue;
                }

                BlockPos sampleCheck = new BlockPos(nx, cur.y(), nz);
                if (!level.isLoaded(sampleCheck)) {
                    diag.blockedUnloaded++;
                    continue;
                }
                if (!colony.isCoordInColony(level, sampleCheck)) {
                    diag.blockedBorder++;
                    continue;
                }

                boolean nearEndpoint = manhattan(nx, nz, start.getX(), start.getZ()) <= 3
                        || manhattan(nx, nz, goal.getX(), goal.getZ()) <= 3;
                int maxDelta = (relaxed || nearEndpoint) ? 2 : 1;
                Integer ny = findWalkableGroundNearY(level, nx, nz, cur.y(), maxDelta, maxDelta);
                boolean isWaterBridge = false;
                if (ny == null && !inRaw && !nearEndpoint) {
                    Integer waterY = findWaterBridgeSurfaceY(level, nx, nz, cur.y());
                    if (waterY != null) {
                        if (waterSpanAlongAxis(level, nx, nz, waterY, d[0], d[1], rawBoxes, bridgeSpanLimit) > 0) {
                            ny = waterY;
                            isWaterBridge = true;
                        } else {
                            diag.blockedWater++;
                        }
                    } else {
                        diag.blockedSlope++;
                    }
                }
                if (ny == null) {
                    continue;
                }
                if (inRaw && !inApron && hasBuildingRoofAbove(level, nx, ny, nz)) {
                    diag.blockedRawBox++;
                    continue;
                }
                int dy = Math.abs(ny - cur.y());

                BlockState ground = level.getBlockState(new BlockPos(nx, ny - 1, nz));
                Block gb = ground.getBlock();
                BlockState above = level.getBlockState(new BlockPos(nx, ny, nz));

                double stepCost;
                if (isWaterBridge) {
                    stepCost = 2.6;
                } else if (gb == Blocks.DIRT_PATH) {
                    stepCost = 0.35;
                } else if (gb == Blocks.OAK_SLAB) {
                    stepCost = 0.45;
                } else if (gb == Blocks.FARMLAND || above.is(BlockTags.CROPS)) {
                    stepCost = 8.5;
                } else if (isConvertibleSoil(gb)) {
                    stepCost = (dy == 0) ? 1.0 : 2.1;
                } else {
                    stepCost = 3.5 + (dy * 1.5);
                }
                if (inRaw && !inApron) {
                    stepCost += 14.0;
                } else if (!inApron && !nearEndpoint && isInsideBoxes(nx, nz, paddedBoxes)) {
                    stepCost += 2.0;
                }

                double tentativeG = cur.g() + stepCost;
                if (tentativeG < gScore.getOrDefault(nKey, Double.MAX_VALUE)) {
                    gScore.put(nKey, tentativeG);
                    cameFrom.put(nKey, curKey);
                    yAt.put(nKey, ny);
                    if (isWaterBridge) bridgeSet.add(nKey);
                    else bridgeSet.remove(nKey);
                    double h = manhattan(nx, nz, goal.getX(), goal.getZ()) * HEURISTIC_WEIGHT;
                    open.add(new Node(nx, nz, ny, tentativeG, tentativeG + h));
                }
            }
        }

        if (foundKey == -1L) {
            return new PathResult(List.of(), Set.of());
        }
        List<BlockPos> reversed = new ArrayList<>();
        Set<Long> pathBridges = new HashSet<>();
        long k = foundKey;
        while (k != startKey) {
            int x = unpackX(k);
            int z = unpackZ(k);
            int y = yAt.getOrDefault(k, start.getY());
            reversed.add(new BlockPos(x, y, z));
            if (bridgeSet.contains(k)) {
                pathBridges.add(k);
            }
            Long prev = cameFrom.get(k);
            if (prev == null) break;
            k = prev;
        }
        reversed.add(start);
        List<BlockPos> result = new ArrayList<>(reversed.size());
        for (int i = reversed.size() - 1; i >= 0; i--) {
            result.add(reversed.get(i));
        }
        return new PathResult(result, pathBridges);
    }

    private static int carveDirtPathAtY(
            IColony colony,
            ServerLevel level,
            int x,
            int z,
            int refY,
            List<int[]> rawBoxes,
            Set<Long> allowedApron,
            boolean allowRelaxedRaw,
            boolean allowBridge,
            Set<Long> bridgeTiles,
            int travelDx,
            int travelDz,
            int bridgeSpanLimit
    ) {
        long xz = packXZ(x, z);
        boolean inRaw = isInsideBoxes(x, z, rawBoxes);
        boolean inApron = allowedApron.contains(xz);
        boolean relaxedRawTile = inRaw && !inApron;
        if (relaxedRawTile && !allowRelaxedRaw) {
            return 0;
        }
        BlockPos loadCheck = new BlockPos(x, refY, z);
        if (!level.isLoaded(loadCheck) || !colony.isCoordInColony(level, loadCheck)) {
            return 0;
        }
        if (!inRaw && allowBridge) {
            Integer waterY = findWaterBridgeSurfaceY(level, x, z, refY);
            if (waterY != null) {
                boolean validBridge = bridgeTiles.contains(xz)
                        || ((travelDx != 0 || travelDz != 0)
                        && waterSpanAlongAxis(level, x, z, waterY, travelDx, travelDz, rawBoxes, bridgeSpanLimit) > 0);
                if (!validBridge) {
                    return 0;
                }
                BlockPos bridgePos = new BlockPos(x, waterY - 1, z);
                BlockPos aboveBridge = new BlockPos(x, waterY, z);
                BlockState atBridge = level.getBlockState(bridgePos);
                if (atBridge.getBlock() == Blocks.OAK_SLAB) {
                    return 0;
                }
                if (isBridgeableWater(atBridge)) {
                    BlockState aboveSt = level.getBlockState(aboveBridge);
                    if (!aboveSt.isAir() && aboveSt.canBeReplaced()) {
                        level.setBlock(aboveBridge, Blocks.AIR.defaultBlockState(), 3);
                    }
                    if (level.getBlockState(aboveBridge).isAir()) {
                        BlockState slab = Blocks.OAK_SLAB.defaultBlockState()
                                .setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP)
                                .setValue(BlockStateProperties.WATERLOGGED, false);
                        level.setBlock(bridgePos, slab, 3);
                        return 1;
                    }
                }
                return 0;
            }
        }

        Integer ny = findWalkableGroundNearY(level, x, z, refY, 2, 2);
        if (ny == null) {
            return 0;
        }
        if (relaxedRawTile && hasBuildingRoofAbove(level, x, ny, z)) {
            return 0;
        }
        BlockPos groundPos = new BlockPos(x, ny - 1, z);
        BlockPos abovePos = new BlockPos(x, ny, z);

        BlockState ground = level.getBlockState(groundPos);
        if (!isConvertibleSoil(ground.getBlock())) {
            return 0;
        }
        BlockState above = level.getBlockState(abovePos);
        if (!above.getFluidState().isEmpty()
                || above.is(BlockTags.CROPS)
                || above.is(BlockTags.LOGS)
                || above.is(BlockTags.DOORS)
                || above.is(BlockTags.FENCE_GATES)
                || above.is(BlockTags.FENCES)
                || above.is(BlockTags.WALLS)
                || above.is(BlockTags.PRESSURE_PLATES)
                || above.is(BlockTags.TRAPDOORS)) {
            return 0;
        }
        if (relaxedRawTile) {
            if (!above.isAir() && !above.canBeReplaced()) {
                return 0;
            }
        } else if (!above.isAir() && !above.canBeReplaced() && !above.is(BlockTags.LEAVES)) {
            return 0;
        }
        if (!above.isAir()) {
            level.setBlock(abovePos, Blocks.AIR.defaultBlockState(), 3);
        }
        level.setBlock(groundPos, Blocks.DIRT_PATH.defaultBlockState(), 3);
        return 1;
    }

    private static boolean isBridgeableWater(BlockState st) {
        if (!st.getFluidState().is(FluidTags.WATER)) {
            return false;
        }
        Block b = st.getBlock();
        return b == Blocks.WATER || b == Blocks.SEAGRASS || b == Blocks.TALL_SEAGRASS
                || b == Blocks.KELP || b == Blocks.KELP_PLANT || st.canBeReplaced();
    }

    private static Integer findWaterBridgeSurfaceY(ServerLevel level, int x, int z, int refY) {
        int minY = level.getMinBuildHeight() + 2;
        int maxY = level.getMaxBuildHeight() - 3;
        int[] offsets = {0, -1, 1, -2, 2};
        for (int off : offsets) {
            int feetY = refY + off;
            if (feetY < minY || feetY > maxY) continue;
            BlockPos waterPos = new BlockPos(x, feetY - 1, z);
            if (!level.isLoaded(waterPos)) continue;
            BlockState below = level.getBlockState(waterPos);
            if (!isBridgeableWater(below)) continue;
            BlockState feet = level.getBlockState(new BlockPos(x, feetY, z));
            BlockState head = level.getBlockState(new BlockPos(x, feetY + 1, z));
            if (feet.getFluidState().isEmpty() && isPassableBody(feet) && isPassableBody(head)) {
                return feetY;
            }
        }
        return null;
    }

    private static int waterSpanAlongAxis(
            ServerLevel level, int x, int z, int waterY, int dx, int dz, List<int[]> rawBoxes, int maxSpan) {
        int span = 1;
        boolean bankPos = false;
        boolean bankNeg = false;

        for (int s = 1; s <= maxSpan; s++) {
            int tx = x + dx * s;
            int tz = z + dz * s;
            if (isInsideBoxes(tx, tz, rawBoxes)) return -1;
            if (findWaterBridgeSurfaceY(level, tx, tz, waterY) != null) {
                span++;
            } else {
                Integer bankY = findWalkableGroundNearY(level, tx, tz, waterY, 2, 2);
                if (bankY != null) {
                    bankPos = true;
                }
                break;
            }
        }
        if (!bankPos) return -1;

        for (int s = 1; s <= maxSpan; s++) {
            int tx = x - dx * s;
            int tz = z - dz * s;
            if (isInsideBoxes(tx, tz, rawBoxes)) return -1;
            if (findWaterBridgeSurfaceY(level, tx, tz, waterY) != null) {
                span++;
            } else {
                Integer bankY = findWalkableGroundNearY(level, tx, tz, waterY, 2, 2);
                if (bankY != null) {
                    bankNeg = true;
                }
                break;
            }
        }
        if (!bankNeg || span > maxSpan) return -1;
        return span;
    }

    private static boolean isConvertibleSoil(Block block) {
        return block == Blocks.GRASS_BLOCK
                || block == Blocks.DIRT
                || block == Blocks.PODZOL
                || block == Blocks.COARSE_DIRT
                || block == Blocks.ROOTED_DIRT;
    }

    private static int manhattan(int x1, int z1, int x2, int z2) {
        return Math.abs(x1 - x2) + Math.abs(z1 - z2);
    }

    private static long packXZ(int x, int z) {
        return (((long) x) << 32) ^ (z & 0xffffffffL);
    }

    private static int unpackX(long packed) {
        return (int) (packed >> 32);
    }

    private static int unpackZ(long packed) {
        return (int) packed;
    }
}
