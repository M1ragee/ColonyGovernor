package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.ITownHall;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.minecolonies.api.tileentities.AbstractTileEntityColonyBuilding;
import com.mirage.colonygovernor.GovernorSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Tuple;
import org.joml.Vector3f;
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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Urbanisme par 8 quartiers en 3 couronnes & analyse environnementale reelle (v1.5.1) :
 * - Couronne 1 — Coeur Civique & Logistique (12..28 blocs de l'HdV) :
 *   Entrepot (priorite absolue au centre), Couriers, Restaurant, Batisseur, Hopital.
 * - Couronne 2 — Couronne Urbaine (24..54 blocs) :
 *   Artisans (proches de l'Entrepot), Maisons/Taverne, Savoir (Ecole, Bibliotheque, Universite).
 * - Couronne 3 — Peripherie & Ressources (38..82 blocs) :
 *   Agricole (Fermes + champs, Elevages, Pecheur), Extraction (Bucheron, Mine), Militaire (Caserne, Archerie).
 * - Courbe de distance "en cloche" + penalite mur-a-mur universelle (evite tout collage de batiments).
 */
public final class ColonyDistricts {

    public enum District {
        CIVIC_LOGISTICS(0, 12, 28, -1),
        RESIDENTIAL(1, 24, 48, 0),
        ARTISAN(2, 24, 46, 1),
        KNOWLEDGE(3, 28, 54, 2),
        AGRICULTURAL(4, 38, 76, 3),
        EXTRACTION(5, 38, 78, 4),
        DEFENSE_LOCAL(6, 18, 74, -1),
        MILITARY(7, 42, 82, 5);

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

    private static final class PreviewSession {
        final ResourceLocation dimension;
        final int colonyId;
        int remainingTicks;

        PreviewSession(ResourceLocation dimension, int colonyId, int remainingTicks) {
            this.dimension = dimension;
            this.colonyId = colonyId;
            this.remainingTicks = remainingTicks;
        }
    }

    private static final Map<UUID, PreviewSession> ACTIVE_PREVIEWS = new ConcurrentHashMap<>();

    private ColonyDistricts() {
    }

    public static void resetAll() {
        BASE_SECTOR_ANGLE.clear();
        ACTIVE_PREVIEWS.clear();
    }

    /** Rayon minimum de scan initial pour preserver la couronne centrale a l'Entrepot & au Coeur Civique. */
    public static int preferredScanMinRadius(String canonicalKey) {
        District d = districtFor(canonicalKey);
        return switch (d) {
            case CIVIC_LOGISTICS -> 12;
            case DEFENSE_LOCAL -> 16;
            case RESIDENTIAL, ARTISAN, KNOWLEDGE -> 24;
            case AGRICULTURAL, EXTRACTION, MILITARY -> 36;
        };
    }

    /** Pivote manuellement l'orientation des 8 quartiers (en degres) et sauvegarde le choix. */
    public static int rotateBaseAngle(IColony colony, int deltaDeg) {
        if (colony == null) return 0;
        int current = getBaseAngle(colony);
        if (current < 0) {
            if (colony.getWorld() instanceof ServerLevel level) {
                ITownHall th = colony.getServerBuildingManager().getTownHall();
                current = th != null ? ensureBaseAngle(colony, level) : 0;
            } else {
                current = 0;
            }
        }
        int next = ((current + deltaDeg) % 360 + 360) % 360;
        BASE_SECTOR_ANGLE.put(ColonyFacade.keyOf(colony), next);
        GovernorSavedData.saveColonySettings(colony);
        return next;
    }

    public static void startPreview(IColony colony, ServerPlayer player) {
        if (colony == null || player == null || !(colony.getWorld() instanceof ServerLevel level)) {
            return;
        }
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null) {
            return;
        }
        int baseAngle = ensureBaseAngle(colony, level);
        ACTIVE_PREVIEWS.put(player.getUUID(), new PreviewSession(level.dimension().location(), colony.getID(), 300));
        spawnPreviewParticles(level, th.getPosition(), baseAngle, player);
        sendDistrictLegend(player, th.getPosition(), baseAngle);
    }

    public static void tickPreviews(MinecraftServer server) {
        if (server == null || ACTIVE_PREVIEWS.isEmpty()) {
            return;
        }
        long tick = server.getTickCount();
        var it = ACTIVE_PREVIEWS.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            PreviewSession session = entry.getValue();
            session.remainingTicks--;
            if (session.remainingTicks <= 0) {
                it.remove();
                continue;
            }
            if (tick % 10 != 0) {
                continue;
            }
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null || !player.level().dimension().location().equals(session.dimension)) {
                it.remove();
                continue;
            }
            IColony colony = ColonyFacade.colonyById(session.dimension, session.colonyId);
            if (colony == null || !(colony.getWorld() instanceof ServerLevel level)) {
                it.remove();
                continue;
            }
            ITownHall th = colony.getServerBuildingManager().getTownHall();
            if (th == null) {
                it.remove();
                continue;
            }
            int baseAngle = ensureBaseAngle(colony, level);
            spawnPreviewParticles(level, th.getPosition(), baseAngle, player);
        }
    }

    private static void spawnPreviewParticles(ServerLevel level, BlockPos center, int baseAngle, ServerPlayer player) {
        DustParticleOptions goldDust = new DustParticleOptions(new Vector3f(1.0f, 0.84f, 0.15f), 1.6f);
        for (int deg = 0; deg < 360; deg += 15) {
            spawnSurfaceDust(level, player, center, deg, 26, goldDust);
        }

        District[] sectors = {
                District.RESIDENTIAL, District.ARTISAN, District.KNOWLEDGE,
                District.AGRICULTURAL, District.EXTRACTION, District.MILITARY
        };
        for (District d : sectors) {
            DustParticleOptions dust = new DustParticleOptions(colorForDistrict(d), 1.8f);
            int centerDeg = (baseAngle + d.sectorSlot() * 60) % 360;
            int borderDeg = (centerDeg - 30 + 360) % 360;
            for (int r = 28; r <= 72; r += 9) {
                spawnSurfaceDust(level, player, center, centerDeg, r, dust);
            }
            for (int r = 28; r <= 64; r += 12) {
                spawnSurfaceDust(level, player, center, borderDeg, r, goldDust);
            }
            int midR = (d.idealMinR() + d.idealMaxR()) / 2;
            for (int off = -20; off <= 20; off += 10) {
                spawnSurfaceDust(level, player, center, (centerDeg + off + 360) % 360, midR, dust);
            }
        }
    }

    private static void spawnSurfaceDust(ServerLevel level, ServerPlayer player, BlockPos center,
                                         int angleDeg, int radius, DustParticleOptions dust) {
        double rad = Math.toRadians(angleDeg);
        int x = center.getX() + (int) Math.round(Math.cos(rad) * radius);
        int z = center.getZ() + (int) Math.round(Math.sin(rad) * radius);
        BlockPos probe = new BlockPos(x, center.getY(), z);
        if (!level.isLoaded(probe)) {
            return;
        }
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        level.sendParticles(player, dust, true, x + 0.5, y + 1.4, z + 0.5, 1, 0.0, 0.25, 0.0, 0.0);
    }

    private static void sendDistrictLegend(ServerPlayer player, BlockPos center, int baseAngle) {
        player.sendSystemMessage(Component.translatable("com.colonygovernor.msg.districts_header", baseAngle));
        District[] sectors = {
                District.RESIDENTIAL, District.ARTISAN, District.KNOWLEDGE,
                District.AGRICULTURAL, District.EXTRACTION, District.MILITARY
        };
        for (District d : sectors) {
            int centerDeg = (baseAngle + d.sectorSlot() * 60) % 360;
            double rad = Math.toRadians(centerDeg);
            int midR = (d.idealMinR() + d.idealMaxR()) / 2;
            int tx = center.getX() + (int) Math.round(Math.cos(rad) * midR);
            int tz = center.getZ() + (int) Math.round(Math.sin(rad) * midR);
            player.sendSystemMessage(Component.translatable(
                    "com.colonygovernor.msg.district_entry",
                    Component.translatable("com.colonygovernor.district." + d.name().toLowerCase(Locale.ROOT)),
                    cardinalFromAngle(centerDeg),
                    tx,
                    tz
            ));
        }
    }

    private static Vector3f colorForDistrict(District d) {
        return switch (d) {
            case RESIDENTIAL -> new Vector3f(0.25f, 0.90f, 0.35f);
            case ARTISAN -> new Vector3f(0.95f, 0.55f, 0.15f);
            case KNOWLEDGE -> new Vector3f(0.20f, 0.82f, 0.95f);
            case AGRICULTURAL -> new Vector3f(0.92f, 0.92f, 0.20f);
            case EXTRACTION -> new Vector3f(0.72f, 0.35f, 0.92f);
            case MILITARY -> new Vector3f(0.95f, 0.22f, 0.22f);
            default -> new Vector3f(1.0f, 0.84f, 0.15f);
        };
    }

    private static String cardinalFromAngle(int deg) {
        String[] dirs = {"E", "SE", "S", "SW", "W", "NW", "N", "NE"};
        int idx = ((deg + 22) % 360) / 45;
        return dirs[Math.max(0, Math.min(7, idx))];
    }

    public static int getBaseAngle(IColony colony) {
        return BASE_SECTOR_ANGLE.getOrDefault(ColonyFacade.keyOf(colony), -1);
    }

    public static void setBaseAngleInternal(IColony colony, int angleDeg) {
        if (colony != null && angleDeg >= 0) {
            BASE_SECTOR_ANGLE.put(ColonyFacade.keyOf(colony), angleDeg % 360);
        }
    }

    /** Classe tout batiment MineColonies dans l'un des 8 quartiers (Hopital promu au Coeur Civique en v1.5.1). */
    public static District districtFor(String rawKey) {
        String k = rawKey != null ? rawKey.toLowerCase(Locale.ROOT) : "";
        if (k.contains("warehouse") || k.contains("deliveryman") || k.contains("courier")
                || k.contains("cook") || k.contains("restaurant") || k.contains("hospital")
                || k.contains("builder") || k.contains("townhall")) {
            return District.CIVIC_LOGISTICS;
        }
        if (k.contains("citizen") || k.contains("residence") || k.contains("house")
                || k.contains("baker") || k.contains("mystical") || k.contains("tavern")) {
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
        return District.ARTISAN;
    }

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
            int sx = center.getX() + (int) Math.round(Math.cos(rad) * 44.0);
            int sz = center.getZ() + (int) Math.round(Math.sin(rad) * 44.0);
            int trees = countLogsInRadius(level, new BlockPos(sx, center.getY(), sz), 16, 4);
            if (trees > bestWoodCount) {
                bestWoodCount = trees;
                bestWoodSector = sector;
            }
        }
        int baseDeg = ((bestWoodSector - District.EXTRACTION.sectorSlot()) * 60 % 360 + 360) % 360;
        BASE_SECTOR_ANGLE.put(key, baseDeg);
        GovernorSavedData.saveColonySettings(colony);
        return baseDeg;
    }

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

    public static boolean colonyHasFishingWater(IColony colony, ServerLevel level) {
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null || level == null) {
            return false;
        }
        BlockPos c = th.getPosition();
        for (int r = 20; r <= 68; r += 10) {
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

    public static double scoreCandidate(IColony colony, ServerLevel level, BlockPos anchor, String canonicalKey, boolean requiresClaim) {
        return scoreCandidate(colony, level, anchor, new Tuple<>(anchor, anchor), canonicalKey, requiresClaim);
    }

    /**
     * Calcule un score de qualite urbanistique en 3 couronnes + espacement mur-a-mur (v1.5.1).
     */
    public static double scoreCandidate(
            IColony colony,
            ServerLevel level,
            BlockPos anchor,
            Tuple<BlockPos, BlockPos> footprintCorners,
            String canonicalKey,
            boolean requiresClaim
    ) {
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null) {
            return 0.0;
        }
        BlockPos center = th.getPosition();
        String k = canonicalKey != null ? canonicalKey.toLowerCase(Locale.ROOT) : "";
        District district = districtFor(k);
        int baseAngle = ensureBaseAngle(colony, level);
        double score = 100.0;

        if (requiresClaim) {
            score -= 18.0;
        }

        // 1. Score couronne radiale autour de l'Hotel de Ville
        double dist = Math.sqrt(center.distSqr(anchor));
        boolean isWarehouse = k.contains("warehouse");
        boolean isCivicHeart = district == District.CIVIC_LOGISTICS;

        if (dist < district.idealMinR()) {
            double underWeight = (district == District.AGRICULTURAL || district == District.EXTRACTION || district == District.MILITARY)
                    ? 2.2 : 1.8;
            score -= (district.idealMinR() - dist) * underWeight;
        } else if (dist > district.idealMaxR()) {
            // Forte attraction au centre-ville pour l'Entrepot et le Coeur Civique
            double overWeight = isWarehouse ? 2.8 : (isCivicHeart ? 2.0 : 0.9);
            score -= (dist - district.idealMaxR()) * overWeight;
        } else {
            score += isWarehouse ? 34.0 : (isCivicHeart ? 24.0 : 18.0);
            if (isWarehouse) {
                // Dans la couronne 12..28, privilegie la parcelle la plus centrale
                score += Math.max(0.0, (28.0 - dist) * 0.8);
            }
        }

        // 2. Score secteur angulaire du quartier
        if (district.sectorSlot() >= 0) {
            double targetDeg = (baseAngle + district.sectorSlot() * 60.0 + 30.0) % 360.0;
            double actualDeg = (Math.toDegrees(Math.atan2(anchor.getZ() - center.getZ(), anchor.getX() - center.getX())) + 360.0) % 360.0;
            double diff = angularDiff(actualDeg, targetDeg);
            if (diff <= 32.0) {
                score += 28.0 - (diff * 0.4);
            } else {
                score -= (diff - 32.0) * 0.38;
            }
        }

        // 3. Proximite utile en courbe "en cloche" (jamais collee a 0 bloc!) & ressources reelles
        if (k.contains("deliveryman") || k.contains("courier") || district == District.ARTISAN) {
            BlockPos wh = findPrimaryWarehouse(colony);
            if (wh != null) {
                double dWh = Math.sqrt(wh.distSqr(anchor));
                score += bellCurveScore(dWh, 14.0, 26.0, 32.0, 2.2, 0.95);
            }
        }
        if (district == District.DEFENSE_LOCAL) {
            BlockPos uncovered = findUncoveredBarycenter(colony);
            if (uncovered != null) {
                double dUnc = Math.sqrt(uncovered.distSqr(anchor));
                score += bellCurveScore(dUnc, 12.0, 28.0, 44.0, 1.5, 1.05);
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

        // 4. Ancrage sur le premier batiment du meme quartier en cloche (16..30 blocs ideal)
        if (district != District.DEFENSE_LOCAL && !isWarehouse) {
            BlockPos sameDistrictAnchor = findFirstBuiltInDistrict(colony, district);
            if (sameDistrictAnchor != null) {
                double dAnchor = Math.sqrt(sameDistrictAnchor.distSqr(anchor));
                score += bellCurveScore(dAnchor, 16.0, 30.0, 22.0, 1.8, 0.55);
            }
        }

        // 5. Respiration mur-a-mur universelle (tous batiments, y compris L0 et Hotel de Ville)
        int aMinX = Math.min(footprintCorners.getA().getX(), footprintCorners.getB().getX());
        int aMaxX = Math.max(footprintCorners.getA().getX(), footprintCorners.getB().getX());
        int aMinZ = Math.min(footprintCorners.getA().getZ(), footprintCorners.getB().getZ());
        int aMaxZ = Math.max(footprintCorners.getA().getZ(), footprintCorners.getB().getZ());
        boolean isFarmLike = k.contains("farm") || k.contains("plantation");

        for (IBuilding other : colony.getServerBuildingManager().getBuildings().values()) {
            if (other == null) continue;
            int[] ob = resolveBuildingBox(other);
            int gap = boxEdgeGap(aMinX, aMaxX, aMinZ, aMaxZ, ob[0], ob[1], ob[2], ob[3]);

            String otherKey = other.getSchematicName() != null ? other.getSchematicName() : other.getClass().getSimpleName();
            District otherDist = districtFor(otherKey);
            boolean otherFarmLike = otherKey.toLowerCase(Locale.ROOT).contains("farm")
                    || otherKey.toLowerCase(Locale.ROOT).contains("plantation");

            int comfortGap = (isFarmLike || otherFarmLike) ? 14 : 10;
            if (gap < comfortGap) {
                score -= (comfortGap - gap) * 4.5;
            }
            // Marge supplementaire entre quartiers differents (evite les melanges visuels)
            if (district != District.DEFENSE_LOCAL && otherDist != district
                    && otherDist != District.DEFENSE_LOCAL && otherDist != District.CIVIC_LOGISTICS
                    && !(other instanceof ITownHall) && gap < 16) {
                score -= (16 - gap) * 1.4;
            }
        }

        return score;
    }

    /** Courbe de score en cloche : bonus max dans [minIdeal, maxIdeal], penalise trop pres ET trop loin. */
    private static double bellCurveScore(double dist, double minIdeal, double maxIdeal,
                                         double peakBonus, double tooClosePenalty, double tooFarPenalty) {
        if (dist < minIdeal) {
            return peakBonus * 0.4 - (minIdeal - dist) * tooClosePenalty;
        }
        if (dist <= maxIdeal) {
            double mid = (minIdeal + maxIdeal) * 0.5;
            double halfSpan = Math.max(1.0, (maxIdeal - minIdeal) * 0.5);
            double norm = Math.abs(dist - mid) / halfSpan;
            return peakBonus * (1.0 - 0.25 * norm);
        }
        return Math.max(-25.0, peakBonus * 0.75 - (dist - maxIdeal) * tooFarPenalty);
    }

    private static int[] resolveBuildingBox(IBuilding b) {
        Tuple<BlockPos, BlockPos> corners = b.getCorners();
        if (corners == null || corners.getA() == null || corners.getB() == null
                || corners.getA().equals(BlockPos.ZERO) || corners.getB().equals(BlockPos.ZERO)) {
            AbstractTileEntityColonyBuilding te = b.getTileEntity();
            corners = te != null ? te.getSchematicCorners() : null;
        }
        if (corners != null && corners.getA() != null && corners.getB() != null
                && !corners.getA().equals(BlockPos.ZERO) && !corners.getB().equals(BlockPos.ZERO)) {
            return new int[]{
                    Math.min(corners.getA().getX(), corners.getB().getX()),
                    Math.max(corners.getA().getX(), corners.getB().getX()),
                    Math.min(corners.getA().getZ(), corners.getB().getZ()),
                    Math.max(corners.getA().getZ(), corners.getB().getZ())
            };
        }
        BlockPos p = b.getPosition();
        int half = b instanceof ITownHall ? 14 : 8;
        return new int[]{p.getX() - half, p.getX() + half, p.getZ() - half, p.getZ() + half};
    }

    /** Distance mur-a-mur (en blocs, norme de Chebyshev) entre 2 rectangles XZ (0 si chevauchement). */
    private static int boxEdgeGap(int aMinX, int aMaxX, int aMinZ, int aMaxZ,
                                  int bMinX, int bMaxX, int bMinZ, int bMaxZ) {
        int dx = Math.max(0, Math.max(aMinX - bMaxX, bMinX - aMaxX));
        int dz = Math.max(0, Math.max(aMinZ - bMaxZ, bMinZ - aMaxZ));
        return Math.max(dx, dz);
    }

    private static BlockPos findFirstBuiltInDistrict(IColony colony, District target) {
        BlockPos best = null;
        double bestDistToTh = Double.MAX_VALUE;
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        BlockPos center = th != null ? th.getPosition() : BlockPos.ZERO;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!ColonyFacade.isBuiltAndActive(b) || b instanceof ITownHall) continue;
            String raw = b.getSchematicName() != null ? b.getSchematicName() : b.getClass().getSimpleName();
            if (districtFor(raw) == target) {
                double d = b.getPosition().distSqr(center);
                if (d < bestDistToTh) {
                    bestDistToTh = d;
                    best = b.getPosition();
                }
            }
        }
        return best;
    }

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

    /** Compte les buches naturelles dans une zone rectangulaire (utilise pour auditer la zone restreinte du Bucheron). */
    public static int countLogsInBox(ServerLevel level, BlockPos c1, BlockPos c2, int step) {
        if (level == null || c1 == null || c2 == null) {
            return 0;
        }
        int minX = Math.min(c1.getX(), c2.getX());
        int maxX = Math.max(c1.getX(), c2.getX());
        int minZ = Math.min(c1.getZ(), c2.getZ());
        int maxZ = Math.max(c1.getZ(), c2.getZ());
        int minY = Math.max(level.getMinBuildHeight() + 1, Math.min(c1.getY(), c2.getY()) - 2);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, Math.max(c1.getY(), c2.getY()) + 8);
        int count = 0;
        int stride = Math.max(1, step);
        for (int x = minX; x <= maxX; x += stride) {
            for (int z = minZ; z <= maxZ; z += stride) {
                BlockPos probe = new BlockPos(x, minY, z);
                if (!level.isLoaded(probe)) continue;
                for (int y = minY; y <= maxY; y++) {
                    if (level.getBlockState(new BlockPos(x, y, z)).is(BlockTags.LOGS)) {
                        count++;
                        break;
                    }
                }
                if (count >= 12) {
                    return count;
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
