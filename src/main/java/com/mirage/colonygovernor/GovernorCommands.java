package com.mirage.colonygovernor;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.core.colony.buildings.modules.WorkerBuildingModule;
import com.mirage.colonygovernor.core.AutonomyLevel;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.core.ColonyRuntime;
import com.mirage.colonygovernor.core.ColonyState;
import com.mirage.colonygovernor.core.GovernorEngine;
import com.mirage.colonygovernor.core.GovernorRuntime;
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

    /**
     * Trouve la colonie ou se tient le joueur. Si requireManage est vrai, le joueur doit avoir la
     * permission MANAGE_HUTS dans cette colonie.
     */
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
        return 1;
    }

    private static int status(ServerPlayer player, IColony colony) {
        AutonomyLevel level = GovernorManager.getLevel(colony);
        player.sendSystemMessage(Component.translatable(
                "com.colonygovernor.cmd.status",
                colony.getName(),
                Component.translatable(level.translationKey())
        ));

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
        int done = GovernorEngine.approve(colony, id);
        if (done == 0) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.proposal_not_found"));
            return 0;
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
        long now = colony.getWorld().getGameTime();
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
        if (!colony.getServerBuildingManager().hasTownHall()) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.no_town_hall"));
            return 0;
        }

        IBuilding townHall = colony.getServerBuildingManager().getTownHall();
        WorkerBuildingModule module = townHall.getModule(ModGovernorJobs.GOVERNOR_WORK_MODULE);
        if (module == null) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.no_module"));
            return 0;
        }

        if (module.isFull()) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.already_hired"));
            return 1;
        }

        for (ICitizenData citizen : colony.getCitizenManager().getCitizens()) {
            if (citizen.getJob() == null && !citizen.isChild()) {
                if (module.assignCitizen(citizen)) {
                    player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.hired", citizen.getName()));
                    return 1;
                }
            }
        }

        player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.no_unemployed"));
        return 0;
    }

    private static int fire(ServerPlayer player, IColony colony) {
        if (!colony.getServerBuildingManager().hasTownHall()) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.no_town_hall"));
            return 0;
        }

        IBuilding townHall = colony.getServerBuildingManager().getTownHall();
        WorkerBuildingModule module = townHall.getModule(ModGovernorJobs.GOVERNOR_WORK_MODULE);
        if (module == null || module.getAssignedCitizen().isEmpty()) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.none_hired"));
            return 0;
        }

        ICitizenData current = module.getAssignedCitizen().get(0);
        module.removeCitizen(current);
        player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.fired", current.getName()));
        return 1;
    }
}
