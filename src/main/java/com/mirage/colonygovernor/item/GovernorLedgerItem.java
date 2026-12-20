package com.mirage.colonygovernor.item;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.network.GovernorNetwork;
import com.mirage.colonygovernor.network.OpenGovernorPacket;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Registre du Gouverneur : se lie a une colonie (dimension + id en NBT) puis permet d'ouvrir
 * WindowGovernor a distance depuis n'importe quel endroit.
 */
public class GovernorLedgerItem extends Item {

    public static final String TAG_DIMENSION = "ColonyDimension";
    public static final String TAG_COLONY_ID = "ColonyId";
    public static final String TAG_COLONY_NAME = "ColonyName";

    public GovernorLedgerItem(Properties properties) {
        super(properties);
    }

    public static boolean isLinked(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        return tag != null
                && tag.contains(TAG_DIMENSION, Tag.TAG_STRING)
                && tag.contains(TAG_COLONY_ID, Tag.TAG_INT);
    }

    @Nullable
    public static ResourceLocation getDimension(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null || !tag.contains(TAG_DIMENSION, Tag.TAG_STRING)) {
            return null;
        }
        return ResourceLocation.tryParse(tag.getString(TAG_DIMENSION));
    }

    public static int getColonyId(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null || !tag.contains(TAG_COLONY_ID, Tag.TAG_INT)) {
            return -1;
        }
        return tag.getInt(TAG_COLONY_ID);
    }

    public static String getColonyName(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null || !tag.contains(TAG_COLONY_NAME, Tag.TAG_STRING)) {
            return "";
        }
        return tag.getString(TAG_COLONY_NAME);
    }

    public static void bind(ItemStack stack, ResourceLocation dimension, int colonyId, String colonyName) {
        CompoundTag tag = stack.getOrCreateTag();
        tag.putString(TAG_DIMENSION, dimension.toString());
        tag.putInt(TAG_COLONY_ID, colonyId);
        tag.putString(TAG_COLONY_NAME, colonyName != null ? colonyName : ("#" + colonyId));
    }

    @Override
    @NotNull
    public InteractionResultHolder<ItemStack> use(@NotNull Level level, @NotNull Player player, @NotNull InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide) {
            return InteractionResultHolder.success(stack);
        }
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResultHolder.pass(stack);
        }

        if (!isLinked(stack) || serverPlayer.isShiftKeyDown()) {
            return bindToCurrentColony(serverPlayer, stack);
        }
        return openLinkedColony(serverPlayer, stack);
    }

    private static InteractionResultHolder<ItemStack> bindToCurrentColony(ServerPlayer player, ItemStack stack) {
        IColony colony = ColonyFacade.colonyAt(player);
        if (colony == null) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.ledger.no_colony_to_bind"));
            return InteractionResultHolder.fail(stack);
        }
        if (!ColonyFacade.canManage(colony, player)) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.cmd.no_permission"));
            return InteractionResultHolder.fail(stack);
        }

        ResourceLocation dimension = colony.getDimension().location();
        int colonyId = colony.getID();
        String name = colony.getName() != null && !colony.getName().isBlank() ? colony.getName() : ("#" + colonyId);

        bind(stack, dimension, colonyId, name);
        player.sendSystemMessage(Component.translatable(
                "com.colonygovernor.ledger.bound", name, colonyId, dimension.toString()));
        // Memorise la colonie cote client pour le raccourci clavier, sans ouvrir la fenetre au premier clic.
        GovernorNetwork.sendToPlayer(player, new OpenGovernorPacket(dimension, colonyId, name, false));
        return InteractionResultHolder.success(stack);
    }

    private static InteractionResultHolder<ItemStack> openLinkedColony(ServerPlayer player, ItemStack stack) {
        ResourceLocation dimension = getDimension(stack);
        int colonyId = getColonyId(stack);
        String cachedName = getColonyName(stack);

        if (dimension == null || colonyId < 0) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.ledger.invalid_link"));
            return InteractionResultHolder.fail(stack);
        }

        IColony colony = ColonyFacade.colonyById(dimension, colonyId);
        if (colony == null) {
            String displayName = cachedName.isBlank() ? ("#" + colonyId) : cachedName;
            player.sendSystemMessage(Component.translatable(
                    "com.colonygovernor.ledger.colony_missing", displayName, colonyId, dimension.toString()));
            return InteractionResultHolder.fail(stack);
        }

        String realName = colony.getName() != null && !colony.getName().isBlank() ? colony.getName() : ("#" + colonyId);
        if (!ColonyFacade.canManage(colony, player)) {
            player.sendSystemMessage(Component.translatable("com.colonygovernor.ledger.no_permission", realName));
            return InteractionResultHolder.fail(stack);
        }

        if (!realName.equals(cachedName)) {
            bind(stack, dimension, colonyId, realName);
        }

        GovernorNetwork.sendToPlayer(player, new OpenGovernorPacket(dimension, colonyId, realName, true));
        return InteractionResultHolder.success(stack);
    }

    @Override
    public boolean isFoil(@NotNull ItemStack stack) {
        return isLinked(stack) || super.isFoil(stack);
    }

    @Override
    public void appendHoverText(@NotNull ItemStack stack, @Nullable Level level,
                                @NotNull List<Component> tooltip, @NotNull TooltipFlag flag) {
        if (isLinked(stack)) {
            ResourceLocation dim = getDimension(stack);
            int colonyId = getColonyId(stack);
            String name = getColonyName(stack);
            String displayName = name.isBlank() ? ("#" + colonyId) : name;

            tooltip.add(Component.translatable("com.colonygovernor.ledger.tooltip.bound", displayName, colonyId));
            tooltip.add(Component.translatable(
                    "com.colonygovernor.ledger.tooltip.dimension", dim != null ? dim.toString() : "?"));
            tooltip.add(Component.translatable("com.colonygovernor.ledger.tooltip.usage"));
        } else {
            tooltip.add(Component.translatable("com.colonygovernor.ledger.tooltip.unbound"));
        }
        super.appendHoverText(stack, level, tooltip, flag);
    }
}
