package com.mirage.colonygovernor.network;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.ColonyFacade;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Demande client -> serveur de l'etat complet du Gouverneur pour une colonie (dimension + id). */
public record RequestStatePacket(ResourceLocation dimension, int colonyId) {

    public static void encode(RequestStatePacket msg, FriendlyByteBuf buf) {
        buf.writeResourceLocation(msg.dimension());
        buf.writeVarInt(msg.colonyId());
    }

    public static RequestStatePacket decode(FriendlyByteBuf buf) {
        return new RequestStatePacket(buf.readResourceLocation(), buf.readVarInt());
    }

    public static void handle(RequestStatePacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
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
            GovernorNetwork.sendToPlayer(player, StateResponsePacket.fromColony(
                    msg.dimension(), colony, player, Component.empty()
            ));
        });
        ctx.setPacketHandled(true);
    }
}
