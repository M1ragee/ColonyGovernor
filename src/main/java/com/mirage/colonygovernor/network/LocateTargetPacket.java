package com.mirage.colonygovernor.network;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.ColonyFacade;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Paquet client -> serveur pour localiser un citoyen (Glowing 15s + balise) ou un batiment (balise + coords). */
public record LocateTargetPacket(
        ResourceLocation dimension,
        int colonyId,
        LocateKind kind,
        int citizenId,
        BlockPos pos,
        String label
) {
    public enum LocateKind {
        CITIZEN,
        BUILDING
    }

    public static void encode(LocateTargetPacket msg, FriendlyByteBuf buf) {
        buf.writeResourceLocation(msg.dimension());
        buf.writeVarInt(msg.colonyId());
        buf.writeEnum(msg.kind());
        buf.writeVarInt(msg.citizenId());
        buf.writeBlockPos(msg.pos());
        buf.writeUtf(msg.label() != null ? msg.label() : "");
    }

    public static LocateTargetPacket decode(FriendlyByteBuf buf) {
        return new LocateTargetPacket(
                buf.readResourceLocation(),
                buf.readVarInt(),
                buf.readEnum(LocateKind.class),
                buf.readVarInt(),
                buf.readBlockPos(),
                buf.readUtf()
        );
    }

    public static void handle(LocateTargetPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer player = ctx.getSender();
            if (player == null) {
                return;
            }
            IColony colony = ColonyFacade.colonyById(msg.dimension(), msg.colonyId());
            if (colony == null) {
                return;
            }

            BlockPos targetPos = msg.pos();
            String displayName = msg.label().isBlank() ? "?" : msg.label();

            if (msg.kind() == LocateKind.CITIZEN) {
                ICitizenData found = null;
                for (ICitizenData c : colony.getCitizenManager().getCitizens()) {
                    if (c != null && c.getId() == msg.citizenId()) {
                        found = c;
                        break;
                    }
                }
                if (found != null) {
                    if (found.getName() != null && !found.getName().isBlank()) {
                        displayName = found.getName();
                    }
                    var optEntity = found.getEntity();
                    if (optEntity.isPresent()) {
                        var entity = optEntity.get();
                        entity.addEffect(new MobEffectInstance(MobEffects.GLOWING, 300, 0, false, false));
                        targetPos = entity.blockPosition();
                        spawnBeacon(player, targetPos);
                        int dist = (int) Math.round(Math.sqrt(player.blockPosition().distSqr(targetPos)));
                        player.sendSystemMessage(Component.translatable(
                                "com.colonygovernor.msg.located_citizen",
                                displayName, targetPos.getX(), targetPos.getY(), targetPos.getZ(), dist
                        ));
                        return;
                    }
                }
            }

            spawnBeacon(player, targetPos);
            int dist = (int) Math.round(Math.sqrt(player.blockPosition().distSqr(targetPos)));
            player.sendSystemMessage(Component.translatable(
                    "com.colonygovernor.msg.located_building",
                    displayName, targetPos.getX(), targetPos.getY(), targetPos.getZ(), dist
            ));
        });
        ctx.setPacketHandled(true);
    }

    private static void spawnBeacon(ServerPlayer player, BlockPos pos) {
        if (!(player.level() instanceof ServerLevel level)) {
            return;
        }
        double cx = pos.getX() + 0.5;
        double cz = pos.getZ() + 0.5;
        for (int dy = 1; dy <= 24; dy += 2) {
            level.sendParticles(player, ParticleTypes.END_ROD, true, cx, pos.getY() + dy, cz, 3, 0.25, 0.3, 0.25, 0.01);
        }
        level.sendParticles(player, ParticleTypes.HAPPY_VILLAGER, true, cx, pos.getY() + 2.0, cz, 12, 0.6, 0.6, 0.6, 0.05);
    }
}
