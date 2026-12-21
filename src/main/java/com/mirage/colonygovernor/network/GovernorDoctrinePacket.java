package com.mirage.colonygovernor.network;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.core.GovernorDoctrine;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Paquet client -> serveur v1.1 : choix de Doctrine, poids Personnalises (1..5) et Nomination d'un citoyen precis. */
public record GovernorDoctrinePacket(ResourceLocation dimension, int colonyId, Action action, int arg) {

    public enum Action {
        CYCLE_PRESET,
        SET_PRESET,
        CYCLE_WEIGHT,
        HIRE_CITIZEN
    }

    public static void encode(GovernorDoctrinePacket msg, FriendlyByteBuf buf) {
        buf.writeResourceLocation(msg.dimension());
        buf.writeVarInt(msg.colonyId());
        buf.writeEnum(msg.action());
        buf.writeVarInt(msg.arg());
    }

    public static GovernorDoctrinePacket decode(FriendlyByteBuf buf) {
        return new GovernorDoctrinePacket(
                buf.readResourceLocation(),
                buf.readVarInt(),
                buf.readEnum(Action.class),
                buf.readVarInt()
        );
    }

    public static void handle(GovernorDoctrinePacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer player = ctx.getSender();
            if (player == null) return;
            IColony colony = ColonyFacade.colonyById(msg.dimension(), msg.colonyId());
            if (colony == null) {
                GovernorNetwork.sendToPlayer(player, StateResponsePacket.notFound(msg.dimension(), msg.colonyId()));
                return;
            }
            if (!ColonyFacade.canManage(colony, player)) {
                GovernorNetwork.sendToPlayer(player, StateResponsePacket.fromColony(
                        msg.dimension(), colony, player, Component.translatable("com.colonygovernor.gui.no_permission")));
                return;
            }
            Component feedback = switch (msg.action()) {
                case CYCLE_PRESET -> {
                    GovernorDoctrine.Preset next = GovernorDoctrine.cyclePreset(colony);
                    yield Component.translatable("com.colonygovernor.gui.feedback.doctrine_set",
                            Component.translatable(next.titleKey()));
                }
                case SET_PRESET -> {
                    GovernorDoctrine.Preset[] all = GovernorDoctrine.Preset.values();
                    GovernorDoctrine.Preset chosen = (msg.arg() >= 0 && msg.arg() < all.length)
                            ? all[msg.arg()] : GovernorDoctrine.Preset.BUILDER;
                    GovernorDoctrine.setPreset(colony, chosen);
                    yield Component.translatable("com.colonygovernor.gui.feedback.doctrine_set",
                            Component.translatable(chosen.titleKey()));
                }
                case CYCLE_WEIGHT -> {
                    int val = GovernorDoctrine.cycleCustomWeight(colony, msg.arg());
                    GovernorDoctrine.Pillar[] pillars = GovernorDoctrine.Pillar.values();
                    Component pName = (msg.arg() >= 0 && msg.arg() < pillars.length)
                            ? Component.translatable(pillars[msg.arg()].translationKey())
                            : Component.literal("?");
                    yield Component.translatable("com.colonygovernor.gui.feedback.weight_set", pName, val);
                }
                case HIRE_CITIZEN -> {
                    boolean ok = ColonyFacade.hireSpecificGovernor(colony, msg.arg());
                    yield Component.translatable(ok
                            ? "com.colonygovernor.gui.feedback.governor_appointed"
                            : "com.colonygovernor.gui.feedback.governor_appoint_failed");
                }
            };
            GovernorNetwork.sendToPlayer(player, StateResponsePacket.fromColony(msg.dimension(), colony, player, feedback));
        });
        ctx.setPacketHandled(true);
    }
}
