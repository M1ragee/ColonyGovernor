package com.mirage.colonygovernor.network;

import com.mirage.colonygovernor.ColonyGovernorMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;

/** Canal reseau propre a ColonyGovernor (v1.6.1, protocole 15). */
public final class GovernorNetwork {
    private static final String PROTOCOL_VERSION = "15";
    private static SimpleChannel channel;

    private GovernorNetwork() {
    }

    public static void register() {
        if (channel != null) {
            return;
        }
        channel = NetworkRegistry.newSimpleChannel(
                ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "main"),
                () -> PROTOCOL_VERSION,
                PROTOCOL_VERSION::equals,
                PROTOCOL_VERSION::equals
        );

        int id = 0;
        channel.registerMessage(id++, RequestStatePacket.class, RequestStatePacket::encode, RequestStatePacket::decode, RequestStatePacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        channel.registerMessage(id++, StateResponsePacket.class, StateResponsePacket::encode, StateResponsePacket::decode, StateResponsePacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        channel.registerMessage(id++, GovernorActionPacket.class, GovernorActionPacket::encode, GovernorActionPacket::decode, GovernorActionPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        channel.registerMessage(id++, OpenGovernorPacket.class, OpenGovernorPacket::encode, OpenGovernorPacket::decode, OpenGovernorPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        channel.registerMessage(id++, RequestOpenColonyPacket.class, RequestOpenColonyPacket::encode, RequestOpenColonyPacket::decode, RequestOpenColonyPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        channel.registerMessage(id++, GovernorSettingsPacket.class, GovernorSettingsPacket::encode, GovernorSettingsPacket::decode, GovernorSettingsPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        channel.registerMessage(id++, LocateTargetPacket.class, LocateTargetPacket::encode, LocateTargetPacket::decode, LocateTargetPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        channel.registerMessage(id++, DeliverQuestPacket.class, DeliverQuestPacket::encode, DeliverQuestPacket::decode, DeliverQuestPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        channel.registerMessage(id++, GovernorV1SettingsPacket.class, GovernorV1SettingsPacket::encode, GovernorV1SettingsPacket::decode, GovernorV1SettingsPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        channel.registerMessage(id++, GovernorDoctrinePacket.class, GovernorDoctrinePacket::encode, GovernorDoctrinePacket::decode, GovernorDoctrinePacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
    }

    public static void sendToServer(Object packet) {
        if (channel != null) {
            channel.sendToServer(packet);
        }
    }

    public static void sendToPlayer(ServerPlayer player, Object packet) {
        if (channel != null && player != null) {
            channel.send(PacketDistributor.PLAYER.with(() -> player), packet);
        }
    }
}
