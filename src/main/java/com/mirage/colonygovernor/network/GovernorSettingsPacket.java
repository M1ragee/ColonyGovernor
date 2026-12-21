package com.mirage.colonygovernor.network;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.ArchitectPolicy;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.core.NotificationInbox;
import com.mirage.colonygovernor.core.PassiveCoachingManager;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Paquet client -> serveur pour les reglages (coaching passif, auto-pose, notifs chat, boite de reception). */
public record GovernorSettingsPacket(ResourceLocation dimension, int colonyId, SettingAction action) {

    public enum SettingAction {
        TOGGLE_COACHING,
        TOGGLE_AUTO_PLACE,
        CYCLE_NOTIFY_MODE,
        MARK_INBOX_READ,
        CLEAR_INBOX
    }

    public static void encode(GovernorSettingsPacket msg, FriendlyByteBuf buf) {
        buf.writeResourceLocation(msg.dimension());
        buf.writeVarInt(msg.colonyId());
        buf.writeEnum(msg.action());
    }

    public static GovernorSettingsPacket decode(FriendlyByteBuf buf) {
        return new GovernorSettingsPacket(
                buf.readResourceLocation(),
                buf.readVarInt(),
                buf.readEnum(SettingAction.class)
        );
    }

    public static void handle(GovernorSettingsPacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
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

            Component feedback = switch (msg.action()) {
                case TOGGLE_COACHING -> {
                    PassiveCoachingManager.toggle(colony);
                    yield Component.translatable("com.colonygovernor.gui.settings_updated");
                }
                case TOGGLE_AUTO_PLACE -> {
                    ArchitectPolicy.toggleAutoPlace(colony);
                    yield Component.translatable("com.colonygovernor.gui.settings_updated");
                }
                case CYCLE_NOTIFY_MODE -> {
                    NotificationInbox.cycleMode(colony);
                    yield Component.translatable("com.colonygovernor.gui.settings_updated");
                }
                case MARK_INBOX_READ -> {
                    NotificationInbox.markAllRead(colony);
                    yield Component.translatable("com.colonygovernor.gui.inbox_marked_read");
                }
                case CLEAR_INBOX -> {
                    NotificationInbox.clear(colony);
                    yield Component.translatable("com.colonygovernor.gui.inbox_cleared");
                }
            };

            GovernorNetwork.sendToPlayer(player, StateResponsePacket.fromColony(msg.dimension(), colony, player, feedback));
        });
        ctx.setPacketHandled(true);
    }
}
