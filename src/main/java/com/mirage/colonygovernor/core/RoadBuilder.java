package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.ITownHall;
import com.minecolonies.api.tileentities.AbstractTileEntityColonyBuilding;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.GovernorSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Tuple;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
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
 * Constructeur automatique de chemins en terre battue (Blocks.DIRT_PATH) :
 * - Pathfinding A* borne en surface qui evite l'eau, la lave, les falaises (|dy| > 1) et l'interieur des batiments.
 * - Prefere se raccorder aux chemins de terre existants (cout reduit) pour creer un vrai reseau de village.
 * - Ne remplace que la terre/herbe naturelle ; ne casse jamais de batiments, coffres ou cultures.
 */
public final class RoadBuilder {

    private static final int MAX_NODES = 1200;
    private static final int BOX_MARGIN = 18;
    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    private static final Map<String, Boolean> AUTO_PATHS_ENABLED = new ConcurrentHashMap<>();
    private static final Map<String, Set<Long>> CONNECTED_BUILDINGS = new ConcurrentHashMap<>();

    private record Node(int x, int z, int y, double g, double f) {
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

    public static void resetAll() {
        AUTO_PATHS_ENABLED.clear();
        CONNECTED_BUILDINGS.clear();
    }

    private static int pathWidth() {
        return GovernorConfig.SERVER_SPEC.isLoaded() ? GovernorConfig.SERVER.pathWidth.get() : 2;
    }

    /** Connecte progressivement un batiment non relie par cycle (evite tout lag serveur). */
    public static int stepAutoConnect(IColony colony) {
        if (!isAutoPathsEnabled(colony) || !(colony.getWorld() instanceof ServerLevel level)) {
            return 0;
        }
        Set<Long> done = CONNECTED_BUILDINGS.computeIfAbsent(ColonyFacade.keyOf(colony), k -> ConcurrentHashMap.newKeySet());
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null) {
            return 0;
        }
        done.add(th.getPosition().asLong());

        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null || b instanceof ITownHall || !ColonyFacade.isBuiltAndActive(b)) {
                continue;
            }
            long key = b.getPosition().asLong();
            if (done.contains(key)) {
                continue;
            }
            done.add(key);
            return connectBuilding(colony, level, b.getPosition());
        }
        return 0;
    }

    /** Trace immediatement les chemins manquants vers tous les batiments construits. */
    public static int connectAllNow(IColony colony) {
        if (!(colony.getWorld() instanceof ServerLevel level)) {
            return 0;
        }
        Set<Long> done = CONNECTED_BUILDINGS.computeIfAbsent(ColonyFacade.keyOf(colony), k -> ConcurrentHashMap.newKeySet());
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null) {
            return 0;
        }
        done.add(th.getPosition().asLong());
        int totalPlaced = 0;
        int routes = 0;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null || b instanceof ITownHall) {
                continue;
            }
            if (ColonyFacade.isBuiltAndActive(b)) {
                long key = b.getPosition().asLong();
                if (!done.contains(key)) {
                    totalPlaced += connectBuilding(colony, level, b.getPosition());
                    done.add(key);
                    routes++;
                    if (routes >= 6) {
                        break;
                    }
                }
            }
        }
        if (totalPlaced > 0) {
            NotificationInbox.push(colony, "roads:built:" + ColonyFacade.gameTime(colony), Component.translatable(
                    "com.colonygovernor.msg.road_built", colony.getName(), totalPlaced
            ));
        }
        return totalPlaced;
    }

    /** Relie une position de batiment au batiment existant le plus proche (ou l'Hotel de Ville). */
    public static int connectBuilding(IColony colony, ServerLevel level, BlockPos targetPos) {
        if (colony == null || level == null || targetPos == null) {
            return 0;
        }
        BlockPos nearest = findNearestOtherBuilding(colony, targetPos);
        if (nearest == null || nearest.distSqr(targetPos) < 25.0) {
            return 0;
        }
        if (!level.isLoaded(targetPos) || !level.isLoaded(nearest)) {
            return 0;
        }

        List<int[]> boxes = collectBuildingBoxes(colony, targetPos, nearest);
        List<BlockPos> path = findPathAStar(level, targetPos, nearest, boxes);
        if (path.isEmpty()) {
            return 0;
        }

        int width = pathWidth();
        int changed = 0;
        for (int i = 0; i < path.size(); i++) {
            BlockPos p = path.get(i);
            changed += carveDirtPath(level, p.getX(), p.getZ(), boxes);
            if (width >= 2 && i + 1 < path.size()) {
                BlockPos next = path.get(i + 1);
                int dx = next.getX() - p.getX();
                int dz = next.getZ() - p.getZ();
                // Largeur perpendiculaire
                int px = -dz;
                int pz = dx;
                changed += carveDirtPath(level, p.getX() + px, p.getZ() + pz, boxes);
                if (width >= 3) {
                    changed += carveDirtPath(level, p.getX() - px, p.getZ() - pz, boxes);
                }
            }
        }
        if (changed > 0) {
            CONNECTED_BUILDINGS.computeIfAbsent(ColonyFacade.keyOf(colony), k -> ConcurrentHashMap.newKeySet())
                    .add(targetPos.asLong());
        }
        return changed;
    }

    private static BlockPos findNearestOtherBuilding(IColony colony, BlockPos from) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null || b.getPosition().equals(from)) {
                continue;
            }
            if (!ColonyFacade.isBuiltAndActive(b) && !(b instanceof ITownHall)) {
                continue;
            }
            double d = b.getPosition().distSqr(from);
            if (d < bestDist) {
                bestDist = d;
                best = b.getPosition();
            }
        }
        if (best != null) {
            return best;
        }
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        return (th != null && !th.getPosition().equals(from)) ? th.getPosition() : null;
    }

    private static List<int[]> collectBuildingBoxes(IColony colony, BlockPos start, BlockPos goal) {
        List<int[]> boxes = new ArrayList<>();
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null) continue;
            BlockPos bp = b.getPosition();
            if (bp.equals(start) || bp.equals(goal)) continue;

            Tuple<BlockPos, BlockPos> corners = b.getCorners();
            if (corners == null || corners.getA() == null || corners.getB() == null
                    || corners.getA().equals(BlockPos.ZERO) || corners.getB().equals(BlockPos.ZERO)) {
                AbstractTileEntityColonyBuilding te = b.getTileEntity();
                corners = te != null ? te.getSchematicCorners() : null;
            }
            if (corners != null && corners.getA() != null && corners.getB() != null
                    && !corners.getA().equals(BlockPos.ZERO) && !corners.getB().equals(BlockPos.ZERO)) {
                int minX = Math.min(corners.getA().getX(), corners.getB().getX()) - 1;
                int maxX = Math.max(corners.getA().getX(), corners.getB().getX()) + 1;
                int minZ = Math.min(corners.getA().getZ(), corners.getB().getZ()) - 1;
                int maxZ = Math.max(corners.getA().getZ(), corners.getB().getZ()) + 1;
                boxes.add(new int[]{minX, maxX, minZ, maxZ});
            }
        }
        return boxes;
    }

    private static boolean isInsideBoxes(int x, int z, List<int[]> boxes) {
        for (int[] box : boxes) {
            if (x >= box[0] && x <= box[1] && z >= box[2] && z <= box[3]) {
                return true;
            }
        }
        return false;
    }

    private static List<BlockPos> findPathAStar(ServerLevel level, BlockPos start, BlockPos goal, List<int[]> boxes) {
        int minX = Math.min(start.getX(), goal.getX()) - BOX_MARGIN;
        int maxX = Math.max(start.getX(), goal.getX()) + BOX_MARGIN;
        int minZ = Math.min(start.getZ(), goal.getZ()) - BOX_MARGIN;
        int maxZ = Math.max(start.getZ(), goal.getZ()) + BOX_MARGIN;

        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
        Map<Long, Double> gScore = new HashMap<>();
        Map<Long, Long> cameFrom = new HashMap<>();
        Set<Long> closed = new HashSet<>();

        int startY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, start.getX(), start.getZ());
        long startKey = packXZ(start.getX(), start.getZ());
        gScore.put(startKey, 0.0);
        open.add(new Node(start.getX(), start.getZ(), startY, 0.0, manhattan(start.getX(), start.getZ(), goal.getX(), goal.getZ())));

        int expanded = 0;
        long foundKey = -1L;

        while (!open.isEmpty() && expanded < MAX_NODES) {
            Node cur = open.poll();
            long curKey = packXZ(cur.x(), cur.z());
            if (!closed.add(curKey)) {
                continue;
            }
            expanded++;

            if (manhattan(cur.x(), cur.z(), goal.getX(), goal.getZ()) <= 3) {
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
                boolean nearEndpoints = manhattan(nx, nz, start.getX(), start.getZ()) <= 4
                        || manhattan(nx, nz, goal.getX(), goal.getZ()) <= 4;
                if (!nearEndpoints && isInsideBoxes(nx, nz, boxes)) {
                    continue;
                }

                BlockPos sampleCheck = new BlockPos(nx, cur.y(), nz);
                if (!level.isLoaded(sampleCheck)) {
                    continue;
                }

                int ny = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, nx, nz);
                int dy = Math.abs(ny - cur.y());
                if (dy > 1 && !nearEndpoints) {
                    continue;
                }

                BlockPos groundPos = new BlockPos(nx, ny - 1, nz);
                BlockState ground = level.getBlockState(groundPos);
                if (!ground.getFluidState().isEmpty() || !ground.isSolid()) {
                    continue;
                }

                double stepCost;
                Block gb = ground.getBlock();
                if (gb == Blocks.DIRT_PATH) {
                    stepCost = 0.35; // Favorise les chemins existants
                } else if (isConvertibleSoil(gb)) {
                    stepCost = (dy == 0) ? 1.0 : 2.3;
                } else {
                    stepCost = 4.0 + (dy * 1.5);
                }

                double tentativeG = cur.g() + stepCost;
                if (tentativeG < gScore.getOrDefault(nKey, Double.MAX_VALUE)) {
                    gScore.put(nKey, tentativeG);
                    cameFrom.put(nKey, curKey);
                    double h = manhattan(nx, nz, goal.getX(), goal.getZ());
                    open.add(new Node(nx, nz, ny, tentativeG, tentativeG + h));
                }
            }
        }

        if (foundKey == -1L) {
            return List.of();
        }
        List<BlockPos> reversed = new ArrayList<>();
        long k = foundKey;
        while (k != startKey) {
            int x = unpackX(k);
            int z = unpackZ(k);
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            reversed.add(new BlockPos(x, y, z));
            Long prev = cameFrom.get(k);
            if (prev == null) break;
            k = prev;
        }
        List<BlockPos> result = new ArrayList<>(reversed.size());
        for (int i = reversed.size() - 1; i >= 0; i--) {
            result.add(reversed.get(i));
        }
        return result;
    }

    private static int carveDirtPath(ServerLevel level, int x, int z, List<int[]> boxes) {
        if (isInsideBoxes(x, z, boxes)) {
            return 0;
        }
        BlockPos loadCheck = new BlockPos(x, 64, z);
        if (!level.isLoaded(loadCheck)) {
            return 0;
        }
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        BlockPos groundPos = new BlockPos(x, y - 1, z);
        BlockPos abovePos = new BlockPos(x, y, z);

        BlockState ground = level.getBlockState(groundPos);
        if (!isConvertibleSoil(ground.getBlock())) {
            return 0;
        }
        BlockState above = level.getBlockState(abovePos);
        if (!above.getFluidState().isEmpty() || above.is(BlockTags.CROPS)) {
            return 0;
        }
        if (!above.isAir() && !above.canBeReplaced()) {
            return 0;
        }
        if (!above.isAir()) {
            level.setBlock(abovePos, Blocks.AIR.defaultBlockState(), 3);
        }
        level.setBlock(groundPos, Blocks.DIRT_PATH.defaultBlockState(), 3);
        return 1;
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
