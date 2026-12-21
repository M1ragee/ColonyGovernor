package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingBuilder;
import com.mirage.colonygovernor.GovernorConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.DiggerItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Soulage les Batisseurs et ouvriers dont les stocks/racks sont satures :
 * 1. Declenche une demande prioritaire de collecte (IBuilding.createPickupRequest) vers les Couriers.
 * 2. Si aucun Courier n'est disponible ou qu'ils sont surcharges et que le stock est critique (>= 90%),
 *    propose/deplace les surplus inutiles vers l'Entrepot sans jamais retirer les materiaux requis du chantier.
 */
public final class StockReliefPolicy implements GovernorPolicy {

    private static final long PICKUP_COOLDOWN_TICKS = 20L * 90L;
    private static final Map<String, Long> LAST_PICKUP_TICK = new ConcurrentHashMap<>();

    public static void resetAll() {
        LAST_PICKUP_TICK.clear();
    }

    @Override
    public String id() {
        return "stock_relief";
    }

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        if (GovernorConfig.SERVER_SPEC.isLoaded() && !GovernorConfig.SERVER.enableStockRelief.get()) {
            return List.of();
        }
        List<CitizenPulseMonitor.RackStatus> saturated = CitizenPulseMonitor.saturatedBuildings(colony);
        if (saturated.isEmpty()) {
            return List.of();
        }

        ColonyDiagnostics.CourierReport courierDiag = ColonyDiagnostics.inspectCouriers(colony);
        boolean couriersStrained = courierDiag.staffedCouriers() == 0 || courierDiag.isOverloaded();
        long now = ColonyFacade.gameTime(colony);
        List<GovernorAction> actions = new ArrayList<>();

        for (CitizenPulseMonitor.RackStatus rs : saturated) {
            IBuilding building = colony.getServerBuildingManager().getBuildings().get(rs.buildingPos());
            if (building == null || building instanceof IWareHouse) {
                continue;
            }

            // 1. Demande de pickup Courier (avec cooldown)
            String cdKey = ColonyFacade.keyOf(colony) + "#" + rs.buildingPos().asLong();
            long last = LAST_PICKUP_TICK.getOrDefault(cdKey, -PICKUP_COOLDOWN_TICKS);
            if (courierDiag.staffedCouriers() > 0 && now - last >= PICKUP_COOLDOWN_TICKS) {
                try {
                    if (building.createPickupRequest(10, true)) {
                        LAST_PICKUP_TICK.put(cdKey, now);
                        NotificationInbox.push(colony, "pickup:" + cdKey, Component.translatable(
                                "com.colonygovernor.msg.pickup_requested",
                                colony.getName(), rs.buildingName(), rs.fillPercent()
                        ));
                    }
                } catch (RuntimeException ignored) {
                }
            }

            // 2. Fallback critique : transfert direct des surplus inutiles vers l'Entrepot
            if (rs.isCritical() && couriersStrained && !colony.getServerBuildingManager().getWareHouses().isEmpty()) {
                BlockPos bPos = rs.buildingPos();
                String bName = rs.buildingName();
                int pct = rs.fillPercent();
                actions.add(new GovernorAction(
                        id(),
                        "drain:" + bPos.asLong(),
                        Component.translatable("com.colonygovernor.policy.stock_relief_summary", bName, pct),
                        Component.translatable("com.colonygovernor.policy.stock_relief_title", bName, pct),
                        Component.translatable("com.colonygovernor.policy.stock_relief_target", rs.usedSlots(), rs.totalSlots()),
                        Component.translatable("com.colonygovernor.policy.stock_relief_why"),
                        86,
                        c -> drainExcessToWarehouse(c, bPos)
                ));
            }
        }
        return actions;
    }

    private static int drainExcessToWarehouse(IColony colony, BlockPos buildingPos) {
        IBuilding building = colony.getServerBuildingManager().getBuildings().get(buildingPos);
        if (building == null || building instanceof IWareHouse) {
            return 0;
        }
        BuildingBuilder builder = building instanceof BuildingBuilder bb ? bb : null;
        List<IItemHandler> handlers = building.getHandlers();
        if (handlers == null || handlers.isEmpty()) {
            return 0;
        }

        int movedStacks = 0;
        for (IItemHandler handler : handlers) {
            if (handler == null) continue;
            int slots = handler.getSlots();
            for (int i = 0; i < slots && movedStacks < 12; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (stack.isEmpty()) continue;
                if (isProtectedStack(stack, builder)) continue;

                ItemStack extracted = handler.extractItem(i, stack.getCount(), false);
                if (extracted.isEmpty()) continue;
                ItemStack leftover = GovernorTools.depositItem(colony, extracted);
                if (!leftover.isEmpty()) {
                    handler.insertItem(i, leftover, false);
                }
                if (leftover.getCount() < extracted.getCount()) {
                    movedStacks++;
                }
            }
        }
        return movedStacks;
    }

    private static boolean isProtectedStack(ItemStack stack, BuildingBuilder builder) {
        if (stack.getItem() instanceof DiggerItem || stack.getItem() instanceof SwordItem
                || stack.getItem() instanceof ArmorItem || stack.isEdible()) {
            return true;
        }
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (id != null && "minecolonies".equals(id.getNamespace()) && id.getPath().startsWith("blockhut")) {
            return true;
        }
        if (builder != null) {
            try {
                if (builder.requiresResourceForBuilding(stack)) {
                    return true;
                }
            } catch (RuntimeException ignored) {
            }
        }
        return false;
    }
}
