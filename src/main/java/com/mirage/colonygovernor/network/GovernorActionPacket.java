package com.mirage.colonygovernor.network;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.GovernorManager;
import com.mirage.colonygovernor.core.AutonomyLevel;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.core.GovernorEngine;
import com.mirage.colonygovernor.core.GovernorRuntime;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Action client -> serveur depuis WindowGovernor. Le serveur reverifie toujours MANAGE_HUTS. */
public record GovernorActionPacket(ResourceLocation dimension, int colonyId, ActionType actionType, int arg) {

    public enum ActionType {
        SET_MODE,
        APPROVE,
        REJECT,
        RUN_CYCLE,
        HIRE,
        FIRE
    }

    public static void encode(GovernorActionPacket msg, FriendlyByteBuf buf) {
        buf.writeResourceLocation(msg.dimension());
        buf.writeVarInt(msg.colonyId());
        buf.writeEnum(msg.actionType());
        buf.writeVarInt(msg.arg());
    }

    public static GovernorActionPacket decode(FriendlyByteBuf buf) {
        return new GovernorActionPacket(
                buf.readResourceLocation(),
                buf.readVarInt(),
                buf.readEnum(ActionType.class),
                buf.readVarInt()
        );
    }

    public static void handle(GovernorActionPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer player = ctx.getSender();
            if (player == null) {
                return;
            }
            IColony colony = ColonyFacade.colonyById(msg.dimension(), msg.colonyId());
            if (colony == null) {
                GovernorNetwork.sendToPlayer(player, StateResponsePacket.notFound(msg.dimension(), msg.colonyId()));
                return;
            }
            if (!ColonyFacade.canManage(colony, player)) {
                GovernorNetwork.sendToPlayer(player, StateResponsePacket.fromColony(
                        msg.dimension(), colony, player, Component.translatable("com.colonygovernor.gui.no_permission")
                ));
                return;
            }

            Component feedback = executeAction(colony, msg.actionType(), msg.arg());
            GovernorNetwork.sendToPlayer(player, StateResponsePacket.fromColony(
                    msg.dimension(), colony, player, feedback
            ));
        });
        ctx.setPacketHandled(true);
    }

    private static Component executeAction(IColony colony, ActionType type, int arg) {
        return switch (type) {
            case SET_MODE -> {
                AutonomyLevel[] levels = AutonomyLevel.values();
                AutonomyLevel target = (arg >= 0 && arg < levels.length) ? levels[arg] : AutonomyLevel.OFF;
                GovernorManager.setLevel(colony, target);
                yield Component.translatable(
                        "com.colonygovernor.gui.feedback.mode_set",
                        Component.translatable(target.translationKey())
                );
            }
            case APPROVE -> {
                int done = GovernorEngine.approve(colony, arg);
                yield done > 0
                        ? Component.translatable("com.colonygovernor.gui.feedback.approved", done)
                        : Component.translatable("com.colonygovernor.cmd.approved_noop");
            }
            case REJECT -> {
                int done = GovernorEngine.reject(colony, arg);
                yield done > 0
                        ? Component.translatable("com.colonygovernor.gui.feedback.rejected", done)
                        : Component.translatable("com.colonygovernor.cmd.proposal_not_found");
            }
            case RUN_CYCLE -> {
                if (GovernorManager.getLevel(colony) == AutonomyLevel.OFF) {
                    yield Component.translatable("com.colonygovernor.cmd.off");
                }
                int changes = GovernorEngine.runCycle(colony);
                yield Component.translatable(
                        "com.colonygovernor.gui.feedback.run_done",
                        changes,
                        GovernorRuntime.of(colony).pendingCount()
                );
            }
            case HIRE -> {
                GovernorManager.HireResult result = GovernorManager.hireGovernor(colony);
                yield switch (result.status()) {
                    case NO_TOWN_HALL -> Component.translatable("com.colonygovernor.cmd.no_town_hall");
                    case NO_MODULE -> Component.translatable("com.colonygovernor.cmd.no_module");
                    case TOWN_HALL_TOO_LOW -> Component.translatable("com.colonygovernor.cmd.town_hall_level", result.requiredLevel());
                    case ALREADY_HIRED -> Component.translatable("com.colonygovernor.cmd.already_hired");
                    case NO_UNEMPLOYED -> Component.translatable("com.colonygovernor.cmd.no_unemployed");
                    case HIRED -> Component.translatable("com.colonygovernor.cmd.hired", result.citizenName());
                };
            }
            case FIRE -> {
                GovernorManager.FireResult result = GovernorManager.fireGovernor(colony);
                yield switch (result.status()) {
                    case NO_TOWN_HALL -> Component.translatable("com.colonygovernor.cmd.no_town_hall");
                    case NONE_HIRED -> Component.translatable("com.colonygovernor.cmd.none_hired");
                    case FIRED -> Component.translatable("com.colonygovernor.cmd.fired", result.citizenName());
                };
            }
        };
    }
}
