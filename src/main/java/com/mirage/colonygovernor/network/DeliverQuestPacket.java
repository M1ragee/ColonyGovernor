package com.mirage.colonygovernor.network;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.core.GovernorQuestManager;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Paquet client -> serveur pour livrer en un clic une Requisition du Gouverneur depuis l'inventaire du joueur. */
public record DeliverQuestPacket(ResourceLocation dimension, int colonyId, int questId) {

    public static void encode(DeliverQuestPacket msg, FriendlyByteBuf buf) {
        buf.writeResourceLocation(msg.dimension());
        buf.writeVarInt(msg.colonyId());
        buf.writeVarInt(msg.questId());
    }

    public static DeliverQuestPacket decode(FriendlyByteBuf buf) {
        return new DeliverQuestPacket(buf.readResourceLocation(), buf.readVarInt(), buf.readVarInt());
    }

    public static void handle(DeliverQuestPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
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
                        msg.dimension(), colony, player, Component.translatable("com.colonygovernor.gui.no_permission")));
                return;
            }
            Component feedback = GovernorQuestManager.deliverFromPlayer(colony, player, msg.questId());
            GovernorNetwork.sendToPlayer(player, StateResponsePacket.fromColony(msg.dimension(), colony, player, feedback));
        });
        ctx.setPacketHandled(true);
    }
}
