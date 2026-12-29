package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.core.colony.buildings.utils.BuildingBuilderResource;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingBuilder;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lecture reelle facon Resource Scroll sur les chantiers actifs (BuildingBuilder.getNeededResources()).
 * v1.6.2 : utilise res.getAmount() - res.getAvailable() - res.getAmountInDelivery() + res.getItemStack()
 * (car BuildingBuilderResource.getMissingFromPlayer() retourne une valeur negative!).
 */
public final class ResourceScrollReader {

    public record MissingMaterial(
            String displayName,
            Item resolvedItem,
            int missingCount,
            int availableCount,
            int inDeliveryCount,
            String builderName
    ) {
    }

    private static final Map<String, List<MissingMaterial>> LAST_MISSING = new ConcurrentHashMap<>();

    private ResourceScrollReader() {
    }

    public static List<MissingMaterial> lastMissing(IColony colony) {
        return LAST_MISSING.getOrDefault(ColonyFacade.keyOf(colony), List.of());
    }

    public static void resetAll() {
        LAST_MISSING.clear();
    }

    public static List<MissingMaterial> scan(IColony colony, GovernorTools.ToolSet tools) {
        int limit = tools.hasResourceScroll() ? 30 : 3;
        Map<String, MissingMaterial> aggregated = new LinkedHashMap<>();
        int buildersScanned = 0;

        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (!(b instanceof BuildingBuilder bb) || !bb.hasWorkOrder()) {
                continue;
            }
            if (!tools.hasResourceScroll() && buildersScanned >= 1) {
                break;
            }
            buildersScanned++;

            Map<String, BuildingBuilderResource> needed;
            try {
                needed = bb.getNeededResources();
            } catch (RuntimeException e) {
                continue;
            }
            if (needed == null || needed.isEmpty()) {
                continue;
            }
            String builderName = ColonyFacade.buildingDisplayName(bb).getString();

            for (BuildingBuilderResource res : needed.values()) {
                if (res == null) continue;
                ItemStack stack = res.getItemStack();
                Item item = (stack != null && !stack.isEmpty())
                        ? stack.getItem()
                        : ProductionChainAnalyzer.resolveItemFromDescription(res.getName());
                int inBuilding = item != null ? GovernorTools.countPhysicalItemInBuilding(colony, bb, item) : 0;
                int effectiveAvailable = Math.max(res.getAvailable(), inBuilding);
                int missing = Math.max(0, res.getAmount() - effectiveAvailable - res.getAmountInDelivery());
                if (missing <= 0) continue;
                String name = (stack != null && !stack.isEmpty())
                        ? stack.getHoverName().getString()
                        : res.getName();
                if (name == null || name.isBlank()) continue;

                MissingMaterial prev = aggregated.get(name);
                if (prev != null) {
                    aggregated.put(name, new MissingMaterial(
                            name,
                            prev.resolvedItem() != null ? prev.resolvedItem() : item,
                            prev.missingCount() + missing,
                            Math.max(prev.availableCount(), res.getAvailable()),
                            prev.inDeliveryCount() + res.getAmountInDelivery(),
                            builderName
                    ));
                } else {
                    aggregated.put(name, new MissingMaterial(
                            name,
                            item,
                            missing,
                            res.getAvailable(),
                            res.getAmountInDelivery(),
                            builderName
                    ));
                }
            }
        }

        List<MissingMaterial> out = new ArrayList<>(aggregated.values());
        out.sort(Comparator.comparingInt(MissingMaterial::missingCount).reversed());
        if (out.size() > limit) {
            out = new ArrayList<>(out.subList(0, limit));
        }

        LAST_MISSING.put(ColonyFacade.keyOf(colony), List.copyOf(out));

        if (tools.hasResourceScroll()) {
            int questsAdded = 0;
            for (MissingMaterial mm : out) {
                if (mm.resolvedItem() == null || mm.inDeliveryCount() > 0 || mm.availableCount() > 0) {
                    continue;
                }
                int qty = Math.min(64, Math.max(1, mm.missingCount()));
                GovernorQuestManager.ensureRequisition(
                        colony,
                        "scroll:" + ForgeRegistries.ITEMS.getKey(mm.resolvedItem()),
                        mm.resolvedItem(),
                        qty,
                        Component.translatable("com.colonygovernor.quest.reason.builder_material_named", mm.builderName())
                );
                questsAdded++;
                if (questsAdded >= 3) {
                    break;
                }
            }
        }
        return out;
    }
}
