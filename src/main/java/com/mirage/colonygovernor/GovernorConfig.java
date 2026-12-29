package com.mirage.colonygovernor;

import com.mirage.colonygovernor.core.AutonomyLevel;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

public class GovernorConfig {
    public static final ForgeConfigSpec SERVER_SPEC;
    public static final Server SERVER;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();
        SERVER = new Server(builder);
        SERVER_SPEC = builder.build();
    }

    public static class Server {
        public final ForgeConfigSpec.IntValue workIntervalSeconds;
        public final ForgeConfigSpec.IntValue minTownHallLevel;
        public final ForgeConfigSpec.ConfigValue<List<? extends String>> excludedBuildings;
        public final ForgeConfigSpec.EnumValue<AutonomyLevel> defaultAutonomy;
        public final ForgeConfigSpec.IntValue maxActionsPerCycle;
        public final ForgeConfigSpec.IntValue proposalLifetimeSeconds;
        public final ForgeConfigSpec.IntValue maxPendingProposals;
        public final ForgeConfigSpec.BooleanValue takeOverNativeHiring;

        // v1.0 - v1.5.1 settings
        public final ForgeConfigSpec.IntValue maxCoachingBonus;
        public final ForgeConfigSpec.BooleanValue enableOverloadBoost;
        public final ForgeConfigSpec.BooleanValue autoPlaceBuildings;
        public final ForgeConfigSpec.IntValue buildingSpacingMargin;
        public final ForgeConfigSpec.BooleanValue autoClaimChunks;
        public final ForgeConfigSpec.IntValue maxAutoClaimDistanceChunks;
        public final ForgeConfigSpec.BooleanValue autoBuildPaths;
        public final ForgeConfigSpec.IntValue pathWidth;
        public final ForgeConfigSpec.BooleanValue enableAutoRecipeTeaching;
        public final ForgeConfigSpec.BooleanValue enableStarterWorkshop;
        public final ForgeConfigSpec.BooleanValue enableStockRelief;
        public final ForgeConfigSpec.IntValue rackSaturationPercent;

        public Server(ForgeConfigSpec.Builder builder) {
            builder.push("governor");

            workIntervalSeconds = builder
                    .comment("Interval in seconds between Governor assignment cycles.")
                    .defineInRange("workIntervalSeconds", 15, 5, 300);

            minTownHallLevel = builder
                    .comment("Minimum Town Hall level required to unlock the Governor position.")
                    .defineInRange("minTownHallLevel", 1, 1, 5);

            excludedBuildings = builder
                    .comment("Building schematic names to ignore during automatic hiring (e.g. [\"guardtower\", \"barracks\"]).")
                    .defineListAllowEmpty("excludedBuildings", List.of(), obj -> obj instanceof String);

            defaultAutonomy = builder
                    .comment("Autonomy level used by colonies that have no explicit setting: OFF, ADVISE (proposes, you approve) or AUTO.")
                    .defineEnum("defaultAutonomy", AutonomyLevel.AUTO);

            maxActionsPerCycle = builder
                    .comment("Maximum number of actions the Governor executes or proposes per cycle.")
                    .defineInRange("maxActionsPerCycle", 5, 1, 50);

            proposalLifetimeSeconds = builder
                    .comment("How long a proposal stays pending (ADVISE mode). A rejected proposal is also not repeated during this time.")
                    .defineInRange("proposalLifetimeSeconds", 600, 30, 3600);

            maxPendingProposals = builder
                    .comment("Maximum number of pending proposals per colony (ADVISE mode).")
                    .defineInRange("maxPendingProposals", 10, 1, 50);

            takeOverNativeHiring = builder
                    .comment("In ADVISE mode, turn off MineColonies' own 'Auto Worker Hiring' town hall setting so that positions are not filled before the Governor can propose. It is restored when leaving ADVISE.")
                    .define("takeOverNativeHiring", true);

            builder.pop();

            builder.push("v1");

            maxCoachingBonus = builder
                    .comment("Maximum passive skill bonus granted by the Governor (scales with INT+KNO, reaching +25 at 99/99 with default formula).")
                    .defineInRange("maxCoachingBonus", 25, 1, 50);

            enableOverloadBoost = builder
                    .comment("Automatically grant Governor Boon + Speed/Haste (no particles, icons in citizen UI) scaled by INT+KNO, becoming permanent on all workers at 99/99.")
                    .define("enableOverloadBoost", true);

            autoPlaceBuildings = builder
                    .comment("Default Auto-Place setting for new colonies: in AUTO mode, place required hut blocks directly instead of only proposing.")
                    .define("autoPlaceBuildings", true);

            buildingSpacingMargin = builder
                    .comment("Minimum wall-to-wall spacing in blocks between placed building footprints (Farms automatically use at least 12 blocks).")
                    .defineInRange("buildingSpacingMargin", 7, 4, 16);

            autoClaimChunks = builder
                    .comment("Allow the Governor to claim missing colony chunks when a required building does not fit inside current borders.")
                    .define("autoClaimChunks", true);

            maxAutoClaimDistanceChunks = builder
                    .comment("Maximum distance in chunks from the Town Hall for automatic chunk claiming.")
                    .defineInRange("maxAutoClaimDistanceChunks", 8, 2, 20);

            autoBuildPaths = builder
                    .comment("Automatically carve natural Dirt Path roads connecting buildings using A* pathfinding.")
                    .define("autoBuildPaths", true);

            pathWidth = builder
                    .comment("Width in blocks of automatically built Dirt Path roads.")
                    .defineInRange("pathWidth", 2, 1, 3);

            enableAutoRecipeTeaching = builder
                    .comment("Allow the Governor to teach missing recipes to compatible built artisan buildings based on real demand.")
                    .define("enableAutoRecipeTeaching", true);

            enableStarterWorkshop = builder
                    .comment("Allow the Governor to deliver early resources (wood/cobble/tools) directly to Builders/workers before Couriers exist, and craft basic starter items/tools when a Crafting Table is stored or placed in the Town Hall.")
                    .define("enableStarterWorkshop", true);

            enableStockRelief = builder
                    .comment("Trigger courier pickup requests when worker/builder racks saturate, and move excess non-needed items to Warehouse when couriers are unavailable or overloaded.")
                    .define("enableStockRelief", true);

            rackSaturationPercent = builder
                    .comment("Rack occupancy percentage threshold considered saturated for Builders.")
                    .defineInRange("rackSaturationPercent", 75, 50, 98);

            builder.pop();
        }
    }
}
