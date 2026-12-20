package com.mirage.colonygovernor;

import com.mirage.colonygovernor.item.GovernorLedgerItem;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/** Enregistrement des items et de l'onglet creatif ColonyGovernor. */
public final class ModGovernorItems {

    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, ColonyGovernorMod.MODID);

    public static final DeferredRegister<CreativeModeTab> CREATIVE_TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, ColonyGovernorMod.MODID);

    public static final RegistryObject<Item> GOVERNOR_LEDGER = ITEMS.register(
            "governor_ledger",
            () -> new GovernorLedgerItem(new Item.Properties().stacksTo(1))
    );

    public static final RegistryObject<CreativeModeTab> GOVERNOR_TAB = CREATIVE_TABS.register(
            "colonygovernor_tab",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.colonygovernor"))
                    .icon(() -> new ItemStack(GOVERNOR_LEDGER.get()))
                    .displayItems((parameters, output) -> output.accept(GOVERNOR_LEDGER.get()))
                    .build()
    );

    private ModGovernorItems() {
    }

    public static void register(IEventBus modEventBus) {
        ITEMS.register(modEventBus);
        CREATIVE_TABS.register(modEventBus);
    }
}
