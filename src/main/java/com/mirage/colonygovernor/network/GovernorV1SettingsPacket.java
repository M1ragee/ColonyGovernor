package com.mirage.colonygovernor.network;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.BlueprintArchitect;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.core.RoadBuilder;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Paquet client -> serveur dedie aux reglages v1.0 (Auto-Claim, Auto-Chemins, Tracer chemins maintenant). */
public record GovernorV1SettingsPacket(ResourceLocation dimension, int colonyId, V1Action action) {

    public enum V1Action {
        TOGGLE_AUTO_PATHS,
        TOGGLE_AUTO_CLAIM,
        BUILD_PATHS_NOW
    }

    public static void encode(GovernorV1SettingsPacket msg, FriendlyByteBuf buf) {
        buf.writeResourceLocation(msg.dimension());
        buf.writeVarInt(msg.colonyId());
        buf.writeEnum(msg.action());
    }

    public static GovernorV1SettingsPacket decode(FriendlyByteBuf buf) {
        return new GovernorV1SettingsPacket(buf.readResourceLocation(), buf.readVarInt(), buf.readEnum(V1Action.class));
    }

    public static void handle(GovernorV1SettingsPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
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
                case TOGGLE_AUTO_PATHS -> {
                    boolean next = RoadBuilder.toggleAutoPaths(colony);
                    yield Component.translatable(next
                            ? "com.colonygovernor.gui.feedback.paths_on"
                            : "com.colonygovernor.gui.feedback.paths_off");
                }
                case TOGGLE_AUTO_CLAIM -> {
                    boolean next = BlueprintArchitect.toggleAutoClaim(colony);
                    yield Component.translatable(next
                            ? "com.colonygovernor.gui.feedback.claim_on"
                            : "com.colonygovernor.gui.feedback.claim_off");
                }
                case BUILD_PATHS_NOW -> {
                    int changed = RoadBuilder.connectAllNow(colony);
                    yield Component.translatable("com.colonygovernor.gui.feedback.paths_built", changed);
                }
            };
            GovernorNetwork.sendToPlayer(player, StateResponsePacket.fromColony(msg.dimension(), colony, player, feedback));
        });
        ctx.setPacketHandled(true);
    }
}
