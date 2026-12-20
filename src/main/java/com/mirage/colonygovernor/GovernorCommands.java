package com.mirage.colonygovernor;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.AutonomyLevel;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.core.ColonyRuntime;
import com.mirage.colonygovernor.core.ColonyState;
import com.mirage.colonygovernor.core.GovernorEngine;
import com.mirage.colonygovernor.core.GovernorRuntime;
import com.mirage.colonygovernor.plan.ColonyPlanEvaluator;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.Locale;

public class GovernorCommands {

    @FunctionalInterface
    private interface ColonyAction {
        int run(ServerPlayer player, IColony colony);
    }

    @FunctionalInterface
    private interface ProposalAction {
        /** @param id numero de la proposition, ou -1 pour toutes */
        int run(ServerPlayer player, IColony colony, int id);
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();

        dispatcher.register(Commands.literal("governor")
                .then(Commands.literal("toggle").executes(ctx -> withColony(ctx, true, GovernorCommands::toggle)))
                .then(Commands.literal("status").executes(ctx -> withColony(ctx, false, GovernorCommands::status)))
                .then(Commands.literal("plan").executes(ctx -> withColony(ctx, false, GovernorCommands::plan)))
                .then(Commands.literal("blockers").executes(ctx -> withColony(ctx, false, GovernorCommands::blockers)))
                .then(Commands.literal("stock").executes(ctx -> withColony(ctx, false, GovernorCommands::stock)))
                .then(Commands.literal("housing").executes(ctx -> withColony(ctx, false, GovernorCommands::housing)))
                .then(modeNode())
                .then(Commands.literal("run").executes(ctx -> withColony(ctx, true, GovernorCommands::run)))
                .then(Commands.literal("proposals").executes(ctx -> withColony(ctx, false, GovernorCommands::proposals)))
                .then(proposalNode("approve", GovernorCommands::approve))
                .then(proposalNode("reject", GovernorCommands::reject))
                .then(Commands.literal("log").executes(ctx -> withColony(ctx, false, GovernorCommands::log)))
                .then(Commands.literal("hire").executes(ctx -> withColony(ctx, true, GovernorCommands::hire)))
                .then(Commands.literal("fire").executes(ctx -> withColony(ctx, true, GovernorCommands::fire)))
        );
    }

    private static LiteralArgumentBuilder<CommandSourceStack> modeNode() {
        LiteralArgumentBuilder<CommandSourceStack> node = Commands.literal("mode");
        for (AutonomyLevel level : AutonomyLevel.values()) {
            node.then(Commands.literal(level.id())
                    .executes(ctx -> withColony(ctx, true, (player, colony) -> setMode(player, colony, level))));
        }
        return node;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> proposalNode(String name, ProposalAction action) {
        return Commands.literal(name)
                .then(Commands.literal("all")
                        .executes(ctx -> withColony(ctx, true, (player, colony) -> action.run(player, colony, -1))))
                .then(Commands.argument("id", IntegerArgumentType.integer(1))
                        .executes(ctx -> {
                            int id = IntegerArgumentType.getInteger(ctx, "id");
                            return withColony(ctx, true, (player, colony) -> action.run(player, colony, id));
                        }));
    }

    private static int withColony(CommandContext<CommandSourceStack> ctx, boolean requireManage, ColonyAction action)
            throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        IColony colony = ColonyFacade.colonyAt(player);

        if (colony == null) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.no_colony"));
            return 0;
        }
        if (requireManage && !ColonyFacade.canManage(colony, player)) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.no_permission"));
            return 0;
        }
        return action.run(player, colony);
    }

    // ------------------------------------------------------------------ autonomie

    private static int toggle(ServerPlayer player, IColony colony) {
        boolean enabled = GovernorManager.toggleColony(colony);
        String stateKey = enabled ? "com.colonygovernor.state.enabled" : "com.colonygovernor.state.paused";
        player.sendSystemMessage(Component.translatable(
                "com.colonygovernor.cmd.toggle",
                Component.translatable(stateKey),
                colony.getName()
        ));
        return 1;
    }

    private static int setMode(ServerPlayer player, IColony colony, AutonomyLevel level) {
        GovernorManager.setLevel(colony, level);
        player.sendSystemMessage(Component.translatable(
                "com.colonygovernor.cmd.mode",
                colony.getName(),
                Component.translatable(level.translationKey())
        ));
        if (level == AutonomyLevel.ADVISE
                && (ColonyFacade.isNativeAutoHiring(colony) || ColonyFacade.countNativeAutoModules(colony) > 0)) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.advise_warning"));
        }
        return 1;
    }

    private static int status(ServerPlayer player, IColony colony) {
        AutonomyLevel level = GovernorManager.getLevel(colony);
        player.sendSystemMessage(Component.translatable(
                "com.colonygovernor.cmd.status",
                colony.getName(),
                Component.translatable(level.translationKey())
        ));

        var governor = GovernorManager.getAssignedGovernor(colony);
        if (governor.isPresent()) {
            player.sendSystemMessage(Component.translatable(
                    "com.colonygovernor.cmd.status_governor", governor.get().getName()));
        } else {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.status_governor_none"));
        }

        ColonyState state = ColonyFacade.snapshot(colony);
        player.sendSystemMessage(Component.translatable(
                "com.colonygovernor.cmd.status_detail",
                state.citizens(),
                state.maxCitizens(),
                state.unemployed(),
                state.vacantSlots(),
                String.format(Locale.ROOT, "%.1f", state.happiness()),
                GovernorRuntime.of(colony).pendingCount()
        ));

        boolean nativeOn = ColonyFacade.isNativeAutoHiring(colony);
        int nativeModules = ColonyFacade.countNativeAutoModules(colony);
        player.sendSystemMessage(Component.translatable(
                "com.colonygovernor.cmd.status_native",
                Component.translatable(nativeOn ? "com.colonygovernor.state.on" : "com.colonygovernor.state.off"),
                nativeModules
        ));
        if (level == AutonomyLevel.ADVISE && (nativeOn || nativeModules > 0)) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.advise_warning"));
        }
        return 1;
    }

    private static int plan(ServerPlayer player, IColony colony) {
        ColonyPlanEvaluator.PlanProgress progress = ColonyPlanEvaluator.evaluate(colony);
        if (progress.isComplete()) {
            player.sendSystemMessage(Component.translatable(
                    "com.colonygovernor.cmd.plan_complete",
                    progress.completedStages(),
                    progress.totalStages()
            ));
            return 1;
        }

        player.sendSystemMessage(Component.translatable(
                "com.colonygovernor.cmd.plan_header",
                progress.completedStages(),
                progress.totalStages(),
                progress.currentStageName()
        ));
        for (ColonyPlanEvaluator.GoalProgress gp : progress.currentStageGoals()) {
            if (gp.isDone()) {
                player.sendSystemMessage(Component.translatable(
                        "com.colonygovernor.cmd.plan_goal_done",
                        gp.goal().label(),
                        gp.goal().minLevel()
                ));
            } else {
                Component stateText = switch (gp.state()) {
                    case MISSING -> Component.translatable("com.colonygovernor.plan.status.missing");
                    case UNBUILT -> Component.translatable("com.colonygovernor.plan.status.unbuilt", gp.goal().minLevel());
                    case UNSTAFFED -> Component.translatable("com.colonygovernor.plan.status.unstaffed");
                    case DONE -> Component.translatable("com.colonygovernor.plan.status.done");
                };
                player.sendSystemMessage(Component.translatable(
                        "com.colonygovernor.cmd.plan_goal_pending",
                        gp.goal().label(),
                        gp.goal().minLevel(),
                        stateText
                ));
            }
        }
        return 1;
    }

    private static int blockers(ServerPlayer player, IColony colony) {
        ColonyFacade.BlockerSummary summary = ColonyFacade.inspectBlockers(colony, 10);
        ColonyFacade.WarehouseSummary wh = ColonyFacade.inspectWarehouses(colony);

        if (summary.totalBlocked() == 0) {
            player.sendSystemMessage(Component.translatable(
                    "com.colonygovernor.cmd.blockers_none",
                    wh.warehouseCount(), wh.totalItems(), wh.usedSlots(), wh.totalSlots()
            ));
            return 1;
        }

        player.sendSystemMessage(Component.translatable(
                "com.colonygovernor.cmd.blockers_header",
                summary.totalBlocked(), wh.warehouseCount(), wh.totalItems(), wh.usedSlots(), wh.totalSlots()
        ));
        for (ColonyFacade.BlockedRequest req : summary.samples()) {
            player.sendSystemMessage(Component.translatable(
                    "com.colonygovernor.cmd.blockers_row",
                    req.buildingName(), req.itemDescription()
            ));
        }
        return summary.totalBlocked();
    }


    private static int stock(ServerPlayer player, IColony colony) {
        ColonyFacade.WarehouseSummary wh = ColonyFacade.inspectWarehouses(colony);
        var snap = com.mirage.colonygovernor.core.StockTracker.sample(colony);
        player.sendSystemMessage(Component.translatable(
                "com.colonygovernor.cmd.stock_header",
                wh.warehouseCount(), wh.totalItems(), wh.usedSlots(), wh.totalSlots()
        ));
        for (var cat : com.mirage.colonygovernor.core.StockTracker.Category.values()) {
            String rateStr = String.format(Locale.ROOT, "%+.1f/m", snap.rate(cat));
            player.sendSystemMessage(Component.translatable(
                    "com.colonygovernor.cmd.stock_row",
                    cat.name(), snap.count(cat), rateStr
            ));
        }
        return 1;
    }

    private static int housing(ServerPlayer player, IColony colony) {
        var h = ColonyFacade.housingStats(colony);
        String avgStr = String.format(Locale.ROOT, "%.1f", h.avgDistance());
        player.sendSystemMessage(Component.translatable(
                "com.colonygovernor.cmd.housing_summary",
                h.usedBeds(), h.totalBeds(), h.opportunities(), avgStr
        ));
        return 1;
    }

    private static int run(ServerPlayer player, IColony colony) {
        if (GovernorManager.getLevel(colony) == AutonomyLevel.OFF) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.off"));
            return 0;
        }
        int changes = GovernorEngine.runCycle(colony);
        player.sendSystemMessage(Component.translatable(
                "com.colonygovernor.cmd.run",
                changes,
                GovernorRuntime.of(colony).pendingCount()
        ));
        return 1;
    }

    // ------------------------------------------------------------------ propositions et journal

    private static int proposals(ServerPlayer player, IColony colony) {
        var pending = GovernorRuntime.of(colony).pending();
        if (pending.isEmpty()) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.no_proposals"));
            return 1;
        }
        player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.proposals_header"));
        for (ColonyRuntime.Proposal proposal : pending) {
            player.sendSystemMessage(Component.translatable(
                    "com.colonygovernor.cmd.proposal_line", proposal.id(), proposal.action().description()
            ));
        }
        return pending.size();
    }

    private static int approve(ServerPlayer player, IColony colony, int id) {
        ColonyRuntime runtime = GovernorRuntime.of(colony);
        boolean existed = id < 0 ? runtime.pendingCount() > 0 : runtime.find(id) != null;
        int done = GovernorEngine.approve(colony, id);
        if (!existed) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.proposal_not_found"));
            return 0;
        }
        if (done == 0) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.approved_noop"));
            return 1;
        }
        player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.approved", done));
        return 1;
    }

    private static int reject(ServerPlayer player, IColony colony, int id) {
        int done = GovernorEngine.reject(colony, id);
        if (done == 0) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.proposal_not_found"));
            return 0;
        }
        player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.rejected", done));
        return 1;
    }

    private static int log(ServerPlayer player, IColony colony) {
        var entries = GovernorRuntime.of(colony).recentLog(10);
        if (entries.isEmpty()) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.log_empty"));
            return 1;
        }
        long now = ColonyFacade.gameTime(colony);
        player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.log_header"));
        for (ColonyRuntime.LogEntry entry : entries) {
            player.sendSystemMessage(Component.translatable(
                    "com.colonygovernor.cmd.log_entry",
                    Math.max(0, (now - entry.tick()) / 20),
                    Component.translatable(entry.kind().translationKey()),
                    entry.text()
            ));
        }
        return entries.size();
    }

    // ------------------------------------------------------------------ poste de Gouverneur

    private static int hire(ServerPlayer player, IColony colony) {
        GovernorManager.HireResult result = GovernorManager.hireGovernor(colony);
        return switch (result.status()) {
            case NO_TOWN_HALL -> {
                player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.no_town_hall"));
                yield 0;
            }
            case NO_MODULE -> {
                player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.no_module"));
                yield 0;
            }
            case TOWN_HALL_TOO_LOW -> {
                player.sendSystemMessage(Component.translatable(
                        "com.colonygovernor.cmd.town_hall_level", result.requiredLevel()));
                yield 0;
            }
            case ALREADY_HIRED -> {
                player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.already_hired"));
                yield 1;
            }
            case NO_UNEMPLOYED -> {
                player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.no_unemployed"));
                yield 0;
            }
            case HIRED -> {
                player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.hired", result.citizenName()));
                yield 1;
            }
        };
    }

    private static int fire(ServerPlayer player, IColony colony) {
        GovernorManager.FireResult result = GovernorManager.fireGovernor(colony);
        return switch (result.status()) {
            case NO_TOWN_HALL -> {
                player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.no_town_hall"));
                yield 0;
            }
            case NONE_HIRED -> {
                player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.none_hired"));
                yield 0;
            }
            case FIRED -> {
                player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.fired", result.citizenName()));
                yield 1;
            }
        };
    }
}
