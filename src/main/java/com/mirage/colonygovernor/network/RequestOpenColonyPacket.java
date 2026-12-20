package com.mirage.colonygovernor.network;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.ColonyFacade;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * Demande client -> serveur declenchee par la touche clavier pour ouvrir la derniere colonie liee.
 * Le serveur reverifie toujours l'existence de la colonie et la permission MANAGE_HUTS.
 */
public record RequestOpenColonyPacket(ResourceLocation dimension, int colonyId) {

    public static void encode(RequestOpenColonyPacket msg, FriendlyByteBuf buf) {
        buf.writeResourceLocation(msg.dimension());
        buf.writeVarInt(msg.colonyId());
    }

    public static RequestOpenColonyPacket decode(FriendlyByteBuf buf) {
        return new RequestOpenColonyPacket(buf.readResourceLocation(), buf.readVarInt());
    }

    public static void handle(RequestOpenColonyPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer player = ctx.getSender();
            if (player == null) {
                return;
            }
            IColony colony = ColonyFacade.colonyById(msg.dimension(), msg.colonyId());
            if (colony == null) {
                player.sendSystemMessage(Component.translatable(
                        "com.colonygovernor.ledger.colony_missing_short",
                        msg.colonyId(), msg.dimension().toString()));
                return;
            }
            String name = colony.getName() != null && !colony.getName().isBlank()
                    ? colony.getName()
                    : ("#" + colony.getID());
            if (!ColonyFacade.canManage(colony, player)) {
                player.sendSystemMessage(Component.translatable(
                        "com.colonygovernor.ledger.no_permission", name));
                return;
            }
            GovernorNetwork.sendToPlayer(player, new OpenGovernorPacket(msg.dimension(), colony.getID(), name, true));
        });
        ctx.setPacketHandled(true);
    }
}
