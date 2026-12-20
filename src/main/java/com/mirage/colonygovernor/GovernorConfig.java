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
        }
    }
}
