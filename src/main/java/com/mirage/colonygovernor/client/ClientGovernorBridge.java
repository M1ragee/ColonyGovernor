package com.mirage.colonygovernor.client;

import com.mirage.colonygovernor.item.GovernorLedgerItem;
import com.mirage.colonygovernor.network.GovernorNetwork;
import com.mirage.colonygovernor.network.OpenGovernorPacket;
import com.mirage.colonygovernor.network.RequestOpenColonyPacket;
import com.mirage.colonygovernor.network.StateResponsePacket;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * Pont client uniquement entre les paquets reseau, la touche clavier et la fenetre BlockUI active.
 * Jamais reference directement cote serveur dedie (appele via DistExecutor ou classes Dist.CLIENT).
 */
public final class ClientGovernorBridge {
    private static WindowGovernor activeWindow;
    private static ResourceLocation lastDimension;
    private static int lastColonyId = -1;
    private static String lastColonyName = "";

    private ClientGovernorBridge() {
    }

    public static void setActiveWindow(WindowGovernor window) {
        activeWindow = window;
    }

    public static void clearActiveWindow(WindowGovernor window) {
        if (activeWindow == window) {
            activeWindow = null;
        }
    }

    public static void rememberColony(ResourceLocation dimension, int colonyId, String colonyName) {
        if (dimension == null || colonyId < 0) {
            return;
        }
        lastDimension = dimension;
        lastColonyId = colonyId;
        lastColonyName = colonyName != null ? colonyName : "";
    }

    public static void clearLastColony() {
        lastDimension = null;
        lastColonyId = -1;
        lastColonyName = "";
        activeWindow = null;
    }

    public static void handleStateResponse(StateResponsePacket state) {
        WindowGovernor window = activeWindow;
        if (window != null && window.matchesColony(state.dimension(), state.colonyId())) {
            window.applyState(state);
        }
    }

    public static void handleOpenGovernor(OpenGovernorPacket packet) {
        rememberColony(packet.dimension(), packet.colonyId(), packet.colonyName());
        if (packet.openWindow()) {
            new WindowGovernor(packet.dimension(), packet.colonyId(), packet.colonyName()).open();
        }
    }

    /** Declenche par le raccourci clavier : ouvre la derniere colonie liee (ou celle d'un Registre porte). */
    public static void tryOpenLastColony() {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.screen != null) {
            return;
        }

        ResourceLocation dim = lastDimension;
        int id = lastColonyId;

        if (dim == null || id < 0) {
            ItemStack ledger = findLinkedLedger(player);
            if (!ledger.isEmpty()) {
                dim = GovernorLedgerItem.getDimension(ledger);
                id = GovernorLedgerItem.getColonyId(ledger);
                rememberColony(dim, id, GovernorLedgerItem.getColonyName(ledger));
            }
        }

        if (dim == null || id < 0) {
            player.displayClientMessage(Component.translatable("com.colonygovernor.key.no_colony"), true);
            return;
        }

        GovernorNetwork.sendToServer(new RequestOpenColonyPacket(dim, id));
    }

    private static ItemStack findLinkedLedger(Player player) {
        for (ItemStack stack : player.getInventory().items) {
            if (isLinkedLedger(stack)) {
                return stack;
            }
        }
        for (ItemStack stack : player.getInventory().offhand) {
            if (isLinkedLedger(stack)) {
                return stack;
            }
        }
        return ItemStack.EMPTY;
    }

    private static boolean isLinkedLedger(ItemStack stack) {
        return stack.getItem() instanceof GovernorLedgerItem && GovernorLedgerItem.isLinked(stack);
    }
}
