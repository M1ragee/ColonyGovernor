package com.mirage.colonygovernor.network;

import com.mirage.colonygovernor.client.ClientGovernorBridge;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Paquet serveur -> client pour memoriser une colonie liee et ouvrir eventuellement WindowGovernor. */
public record OpenGovernorPacket(ResourceLocation dimension, int colonyId, String colonyName, boolean openWindow) {

    public static void encode(OpenGovernorPacket msg, FriendlyByteBuf buf) {
        buf.writeResourceLocation(msg.dimension());
        buf.writeVarInt(msg.colonyId());
        buf.writeUtf(msg.colonyName() != null ? msg.colonyName() : "");
        buf.writeBoolean(msg.openWindow());
    }

    public static OpenGovernorPacket decode(FriendlyByteBuf buf) {
        return new OpenGovernorPacket(
                buf.readResourceLocation(),
                buf.readVarInt(),
                buf.readUtf(),
                buf.readBoolean()
        );
    }

    public static void handle(OpenGovernorPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() ->
                DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientGovernorBridge.handleOpenGovernor(msg))
        );
        ctx.setPacketHandled(true);
    }
}
