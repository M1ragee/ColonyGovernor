package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.ITownHall;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.mirage.colonygovernor.GovernorSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Urbanisme par 8 quartiers & analyse environnementale reelle (v1.1) :
 * - Oriente automatiquement les secteurs autour de l'Hotel de Ville selon le terrain (foret -> Extraction,
 *   plaines -> Agricole, centre -> Civique/Logistique, etc.) et persiste l'angle de base.
 * - Evalue chaque emplacement candidat selon la proximite de son quartier et les ressources reelles :
 *   * Bucheron : exige des arbres (BlockTags.LOGS) a proximite.
 *   * Pecheur : exige un vrai plan d'eau contigu (>= 36 blocs d'eau) a proximite.
 *   * Ferme : sol fertile plat a ciel ouvert.
 *   * Mine : sous-sol rocheux solide hors eau.
 *   * Tour de Garde : cible le barycentre des batiments non proteges (!isGuardBuildingNear()).
 *   * Couriers / Artisans : fort bonus de proximite a l'Entrepot.
 */
public final class ColonyDistricts {

    public enum District {
        CIVIC_LOGISTICS(0, 12, 28, -1),
        RESIDENTIAL(1, 20, 46, 0),
        ARTISAN(2, 20, 48, 1),
        KNOWLEDGE(3, 26, 58, 2),
        AGRICULTURAL(4, 30, 68, 3),
        EXTRACTION(5, 30, 72, 4),
        DEFENSE_LOCAL(6, 18, 70, -1),
        MILITARY(7, 34, 78, 5);

        private final int id;
        private final int idealMinR;
        private final int idealMaxR;
        private final int sectorSlot; // -1 = pas de secteur angulaire fixe

        District(int id, int idealMinR, int idealMaxR, int sectorSlot) {
            this.id = id;
            this.idealMinR = idealMinR;
            this.idealMaxR = idealMaxR;
            this.sectorSlot = sectorSlot;
        }

        public int id() {
            return id;
        }

        public int idealMinR() {
            return idealMinR;
        }

        public int idealMaxR() {
            return idealMaxR;
        }

        public int sectorSlot() {
            return sectorSlot;
        }
    }

    private static final Map<String, Integer> BASE_SECTOR_ANGLE = new ConcurrentHashMap<>();

    private ColonyDistricts() {
    }

    public static void resetAll() {
        BASE_SECTOR_ANGLE.clear();
    }

    public static int getBaseAngle(IColony colony) {
        return BASE_SECTOR_ANGLE.getOrDefault(ColonyFacade.keyOf(colony), -1);
    }

    public static void setBaseAngleInternal(IColony colony, int angleDeg) {
        if (colony != null && angleDeg >= 0) {
            BASE_SECTOR_ANGLE.put(ColonyFacade.keyOf(colony), angleDeg % 360);
        }
    }

    /** Classe tout batiment MineColonies dans l'un des 8 quartiers. */
    public static District districtFor(String rawKey) {
        String k = rawKey != null ? rawKey.toLowerCase(Locale.ROOT) : "";
        if (k.contains("warehouse") || k.contains("deliveryman") || k.contains("courier")
                || k.contains("cook") || k.contains("restaurant") || k.contains("townhall")) {
            return District.CIVIC_LOGISTICS;
        }
        if (k.contains("citizen") || k.contains("residence") || k.contains("house")
                || k.contains("hospital") || k.contains("baker") || k.contains("mystical") || k.contains("tavern")) {
            return District.RESIDENTIAL;
        }
        if (k.contains("university") || k.contains("school") || k.contains("library")) {
            return District.KNOWLEDGE;
        }
        if (k.contains("farm") || k.contains("fisher") || k.contains("composter")
                || k.contains("cowboy") || k.contains("shepherd") || k.contains("swine")
                || k.contains("chicken") || k.contains("rabbit") || k.contains("beekeeper")
                || k.contains("plantation") || k.contains("florist")) {
            return District.AGRICULTURAL;
        }
        if (k.contains("lumberjack") || k.contains("forester") || k.contains("miner")
                || k.contains("quarry") || k.contains("sifter") || k.contains("nethermine")) {
            return District.EXTRACTION;
        }
        if (k.contains("guardtower")) {
            return District.DEFENSE_LOCAL;
        }
        if (k.contains("barracks") || k.contains("archery") || k.contains("combat") || k.contains("graveyard")) {
            return District.MILITARY;
        }
        if (k.contains("builder")) {
            return District.CIVIC_LOGISTICS;
        }
        return District.ARTISAN;
    }

    /** Calcule ou recupere l'angle de base (0..359) oriente sur la foret/plaines reelles autour de l'Hotel de Ville. */
    public static int ensureBaseAngle(IColony colony, ServerLevel level) {
        String key = ColonyFacade.keyOf(colony);
        Integer existing = BASE_SECTOR_ANGLE.get(key);
        if (existing != null && existing >= 0) {
            return existing;
        }
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null || level == null) {
            return 0;
        }
        BlockPos center = th.getPosition();
        int bestWoodSector = 0;
        int bestWoodCount = -1;
        for (int sector = 0; sector < 6; sector++) {
            double rad = Math.toRadians(sector * 60.0 + 30.0);
            int sx = center.getX() + (int) Math.round(Math.cos(rad) * 38.0);
            int sz = center.getZ() + (int) Math.round(Math.sin(rad) * 38.0);
            int trees = countLogsInRadius(level, new BlockPos(sx, center.getY(), sz), 16, 4);
            if (trees > bestWoodCount) {
                bestWoodCount = trees;
                bestWoodSector = sector;
            }
        }
        // EXTRACTION est le slot 4 -> aligne slot 4 sur bestWoodSector
        int baseDeg = ((bestWoodSector - District.EXTRACTION.sectorSlot()) * 60 % 360 + 360) % 360;
        BASE_SECTOR_ANGLE.put(key, baseDeg);
        GovernorSavedData.saveColonySettings(colony);
        return baseDeg;
    }

    /**
     * Verifie les prerequis environnementaux stricts avant d'accepter un emplacement :
     * - Pecheur : exige un vrai plan d'eau contigu (>= 36 blocs d'eau) a <= 12 blocs.
     * - Bucheron : exige au moins minLogs buches naturelles dans un rayon de 24 blocs.
     */
    public static boolean meetsEnvironmentRequirement(ServerLevel level, BlockPos anchor, String canonicalKey, boolean strictTrees) {
        if (level == null || anchor == null || canonicalKey == null) {
            return true;
        }
        String k = canonicalKey.toLowerCase(Locale.ROOT);
        if (k.contains("fisher")) {
            return hasAdequateWaterBody(level, anchor, 12, 36);
        }
        if (k.contains("lumberjack") || k.contains("forester")) {
            int minLogs = strictTrees ? 12 : 4;
            return countLogsInRadius(level, anchor, 24, 3) >= minLogs;
        }
        return true;
    }

    /** Verifie si la colonie possede au moins un plan d'eau suffisant dans son rayon pour un Pecheur. */
    public static boolean colonyHasFishingWater(IColony colony, ServerLevel level) {
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null || level == null) {
            return false;
        }
        BlockPos c = th.getPosition();
        for (int r = 18; r <= 60; r += 10) {
            for (int a = 0; a < 360; a += 30) {
                double rad = Math.toRadians(a);
                int x = c.getX() + (int) Math.round(Math.cos(rad) * r);
                int z = c.getZ() + (int) Math.round(Math.sin(rad) * r);
                BlockPos probe = new BlockPos(x, c.getY(), z);
                if (level.isLoaded(probe) && hasAdequateWaterBody(level, probe, 8, 36)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Calcule un score de qualite urbanistique et environnementale (plus haut = meilleur emplacement).
     */
    public static double scoreCandidate(IColony colony, ServerLevel level, BlockPos anchor, String canonicalKey, boolean requiresClaim) {
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null) {
            return 0.0;
        }
        BlockPos center = th.getPosition();
        District district = districtFor(canonicalKey);
        int baseAngle = ensureBaseAngle(colony, level);
        double score = 100.0;

        // Penalite legere si claim requis (prefere rester dans le territoire deja claim quand c'est bon)
        if (requiresClaim) {
            score -= 18.0;
        }

        // 1. Score distance radiale ideale du quartier
        double dist = Math.sqrt(center.distSqr(anchor));
        if (dist < district.idealMinR()) {
            score -= (district.idealMinR() - dist) * 1.4;
        } else if (dist > district.idealMaxR()) {
            score -= (dist - district.idealMaxR()) * 0.9;
        } else {
            score += 18.0;
        }

        // 2. Score secteur angulaire du quartier
        if (district.sectorSlot() >= 0) {
            double targetDeg = (baseAngle + district.sectorSlot() * 60.0 + 30.0) % 360.0;
            double actualDeg = (Math.toDegrees(Math.atan2(anchor.getZ() - center.getZ(), anchor.getX() - center.getX())) + 360.0) % 360.0;
            double diff = angularDiff(actualDeg, targetDeg);
            if (diff <= 32.0) {
                score += 28.0 - (diff * 0.4);
            } else {
                score -= (diff - 32.0) * 0.35;
            }
        }

        // 3. Proximite utile & ressources reelles
        String k = canonicalKey.toLowerCase(Locale.ROOT);
        if (k.contains("deliveryman") || k.contains("courier") || district == District.ARTISAN) {
            BlockPos wh = findPrimaryWarehouse(colony);
            if (wh != null) {
                double dWh = Math.sqrt(wh.distSqr(anchor));
                score += Math.max(-20.0, 35.0 - dWh * 0.85);
            }
        }
        if (district == District.DEFENSE_LOCAL) {
            BlockPos uncovered = findUncoveredBarycenter(colony);
            if (uncovered != null) {
                double dUnc = Math.sqrt(uncovered.distSqr(anchor));
                score += Math.max(-25.0, 50.0 - dUnc * 1.1);
            }
        }
        if (k.contains("lumberjack") || k.contains("forester")) {
            int logs = countLogsInRadius(level, anchor, 24, 3);
            score += Math.min(45.0, logs * 1.5);
        } else if (k.contains("fisher")) {
            score += hasAdequateWaterBody(level, anchor, 10, 48) ? 40.0 : 15.0;
        } else if (k.contains("farm") || k.contains("plantation")) {
            BlockState below = level.getBlockState(anchor.below());
            if (below.is(Blocks.GRASS_BLOCK) || below.is(Blocks.DIRT)) {
                score += 20.0;
            }
        } else if (k.contains("beekeeper") || k.contains("florist")) {
            score += Math.min(25.0, countFlowersInRadius(level, anchor, 16) * 2.5);
        } else if (k.contains("miner") || k.contains("quarry")) {
            BlockState deep = level.getBlockState(anchor.below(8));
            if (deep.isSolid() && deep.getFluidState().isEmpty()) {
                score += 18.0;
            }
        }

        return score;
    }

    /** Compte les buches naturelles (BlockTags.LOGS) dans un rayon donne en echantillonnant la surface. */
    public static int countLogsInRadius(ServerLevel level, BlockPos center, int radius, int step) {
        int count = 0;
        for (int dx = -radius; dx <= radius; dx += step) {
            for (int dz = -radius; dz <= radius; dz += step) {
                int x = center.getX() + dx;
                int z = center.getZ() + dz;
                BlockPos check = new BlockPos(x, center.getY(), z);
                if (!level.isLoaded(check)) continue;
                int topY = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                int groundY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                int minY = Math.max(level.getMinBuildHeight() + 1, Math.min(groundY, topY) - 2);
                int maxY = Math.min(level.getMaxBuildHeight() - 1, Math.max(groundY, topY) + 4);
                for (int y = minY; y <= maxY; y++) {
                    if (level.getBlockState(new BlockPos(x, y, z)).is(BlockTags.LOGS)) {
                        count++;
                        break;
                    }
                }
            }
        }
        return count;
    }

    private static int countFlowersInRadius(ServerLevel level, BlockPos center, int radius) {
        int count = 0;
        for (int dx = -radius; dx <= radius; dx += 2) {
            for (int dz = -radius; dz <= radius; dz += 2) {
                int x = center.getX() + dx;
                int z = center.getZ() + dz;
                BlockPos check = new BlockPos(x, center.getY(), z);
                if (!level.isLoaded(check)) continue;
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                if (level.getBlockState(new BlockPos(x, y, z)).is(BlockTags.FLOWERS)) {
                    count++;
                }
            }
        }
        return count;
    }

    /** Verifie la presence d'un plan d'eau contigu d'au moins minWaterBlocks blocs de surface. */
    public static boolean hasAdequateWaterBody(ServerLevel level, BlockPos center, int searchRadius, int minWaterBlocks) {
        BlockPos waterSeed = null;
        outer:
        for (int dx = -searchRadius; dx <= searchRadius; dx += 2) {
            for (int dz = -searchRadius; dz <= searchRadius; dz += 2) {
                int x = center.getX() + dx;
                int z = center.getZ() + dz;
                BlockPos probe = new BlockPos(x, center.getY(), z);
                if (!level.isLoaded(probe)) continue;
                int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                BlockPos surface = new BlockPos(x, y - 1, z);
                if (isWater(level.getBlockState(surface))) {
                    waterSeed = surface;
                    break outer;
                }
            }
        }
        if (waterSeed == null) {
            return false;
        }

        // BFS 2D borne pour verifier que c'est un vrai lac/riviere (pas une flaque de 4 blocs)
        Queue<BlockPos> queue = new ArrayDeque<>();
        Set<Long> visited = new HashSet<>();
        queue.add(waterSeed);
        visited.add(packXZ(waterSeed.getX(), waterSeed.getZ()));
        int waterCount = 0;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

        while (!queue.isEmpty() && waterCount < minWaterBlocks) {
            BlockPos cur = queue.poll();
            waterCount++;
            if (waterCount >= minWaterBlocks) {
                return true;
            }
            for (int[] d : dirs) {
                int nx = cur.getX() + d[0];
                int nz = cur.getZ() + d[1];
                if (Math.abs(nx - waterSeed.getX()) > 16 || Math.abs(nz - waterSeed.getZ()) > 16) continue;
                long key = packXZ(nx, nz);
                if (!visited.add(key)) continue;
                BlockPos np = new BlockPos(nx, waterSeed.getY(), nz);
                if (!level.isLoaded(np)) continue;
                if (isWater(level.getBlockState(np)) || isWater(level.getBlockState(np.below()))) {
                    queue.add(np);
                }
            }
        }
        return waterCount >= minWaterBlocks;
    }

    private static boolean isWater(BlockState state) {
        Block b = state.getBlock();
        return b == Blocks.WATER || !state.getFluidState().isEmpty();
    }

    private static BlockPos findPrimaryWarehouse(IColony colony) {
        List<IWareHouse> whs = colony.getServerBuildingManager().getWareHouses();
        if (whs == null) return null;
        for (IWareHouse wh : whs) {
            if (ColonyFacade.isBuiltAndActive(wh)) {
                return wh.getPosition();
            }
        }
        return null;
    }

    /** Barycentre des batiments batis non proteges par un garde (!isGuardBuildingNear()). */
    public static BlockPos findUncoveredBarycenter(IColony colony) {
        long sx = 0, sy = 0, sz = 0;
        int count = 0;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!ColonyFacade.isBuiltAndActive(b) || ColonyFacade.isGuardBuilding(b)) continue;
            if (!b.isGuardBuildingNear()) {
                BlockPos p = b.getPosition();
                sx += p.getX();
                sy += p.getY();
                sz += p.getZ();
                count++;
            }
        }
        if (count == 0) {
            return null;
        }
        return new BlockPos((int) (sx / count), (int) (sy / count), (int) (sz / count));
    }

    private static double angularDiff(double a, double b) {
        double d = Math.abs(a - b) % 360.0;
        return d > 180.0 ? 360.0 - d : d;
    }

    private static long packXZ(int x, int z) {
        return (((long) x) << 32) ^ (z & 0xffffffffL);
    }
}
