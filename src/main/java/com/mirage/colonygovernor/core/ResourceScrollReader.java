package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.core.colony.buildings.utils.BuildingBuilderResource;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingBuilder;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lecture reelle facon Resource Scroll sur les chantiers actifs (BuildingBuilder.getNeededResources()).
 * Sans l'outil : apercu limite aux 3 premiers materiaux manquants du premier chantier.
 * Avec le Resource Scroll : scan complet de tous les Batisseurs + creation de requisitions precises.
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
            if (!(b instanceof BuildingBuilder bb) || !bb.isBuilt() || !bb.hasWorkOrder()) {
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
                int missing = res.getMissingFromPlayer();
                if (missing <= 0) continue;

                String name = res.getName();
                if (name == null || name.isBlank()) continue;

                MissingMaterial prev = aggregated.get(name);
                if (prev != null) {
                    aggregated.put(name, new MissingMaterial(
                            name,
                            prev.resolvedItem(),
                            prev.missingCount() + missing,
                            Math.max(prev.availableCount(), res.getAvailable()),
                            prev.inDeliveryCount() + res.getAmountInDelivery(),
                            builderName
                    ));
                } else {
                    Item item = ProductionChainAnalyzer.resolveItemFromDescription(name);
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

        // Avec Resource Scroll : cree automatiquement des requisitions precises pour les materiaux critiques absents
        if (tools.hasResourceScroll()) {
            int questsAdded = 0;
            for (MissingMaterial mm : out) {
                if (mm.resolvedItem() == null || mm.inDeliveryCount() > 0 || mm.availableCount() > 0) {
                    continue;
                }
                int qty = Math.min(64, Math.max(1, mm.missingCount()));
                GovernorQuestManager.ensureRequisition(
                        colony,
                        "scroll:" + net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(mm.resolvedItem()),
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
