package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.DiggerItem;
import net.minecraft.world.item.FishingRodItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.common.Tags;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Analyse dynamiquement les requetes bloquees des travailleurs et remonte la chaine de production :
 * - Associe la description de l'objet demande a un vrai Item Forge.
 * - Determine l'artisan MineColonies capable de produire cet objet via les classes/tags Minecraft et Forge.
 * - Verifie dynamiquement si cet artisan est debloque par la recherche Universitaire.
 */
public final class ProductionChainAnalyzer {

    public record ChainRecommendation(
            String missingArtisanKey,
            String requestedItemLabel,
            Item resolvedItem,
            String requestingBuilding,
            boolean lockedByResearch
    ) {
    }

    private static volatile Map<String, Item> NAME_TO_ITEM;

    private ProductionChainAnalyzer() {
    }

    private static Map<String, Item> itemIndex() {
        Map<String, Item> index = NAME_TO_ITEM;
        if (index != null) {
            return index;
        }
        Map<String, Item> built = new HashMap<>();
        for (Item item : ForgeRegistries.ITEMS.getValues()) {
            if (item == null) continue;
            String desc = item.getDescription().getString();
            if (desc != null && !desc.isBlank()) {
                built.putIfAbsent(desc.toLowerCase(Locale.ROOT), item);
            }
            var key = ForgeRegistries.ITEMS.getKey(item);
            if (key != null) {
                built.putIfAbsent(key.getPath().replace('_', ' ').toLowerCase(Locale.ROOT), item);
            }
        }
        NAME_TO_ITEM = built;
        return built;
    }

    public static Item resolveItemFromDescription(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return null;
        }
        String clean = rawText.replaceAll("§.", "").trim().toLowerCase(Locale.ROOT);
        String stripped = clean.replaceFirst("^\\d+x?\\s+", "").trim();

        Map<String, Item> index = itemIndex();
        Item exact = index.get(stripped);
        if (exact != null) {
            return exact;
        }
        Item best = null;
        int bestLen = 0;
        for (Map.Entry<String, Item> entry : index.entrySet()) {
            String k = entry.getKey();
            if (k.length() >= 4 && stripped.contains(k) && k.length() > bestLen) {
                best = entry.getValue();
                bestLen = k.length();
            }
        }
        return best;
    }

    public static String artisanKeyForItem(Item item, String fallbackText) {
        if (item != null) {
            ItemStack stack = new ItemStack(item);
            if (item instanceof DiggerItem || item instanceof SwordItem
                    || item instanceof ArmorItem || item instanceof ShieldItem) {
                return "blacksmith";
            }
            if (item instanceof BowItem || item instanceof FishingRodItem) {
                return "fletcher";
            }
            if (stack.is(Tags.Items.INGOTS) || stack.is(Tags.Items.NUGGETS)) {
                return "smeltery";
            }
            if (stack.is(ItemTags.DOORS) || stack.is(ItemTags.WOODEN_STAIRS)
                    || stack.is(ItemTags.WOODEN_SLABS) || stack.is(ItemTags.WOODEN_FENCES)
                    || stack.is(ItemTags.PLANKS) || stack.is(ItemTags.SIGNS)) {
                return "sawmill";
            }
            if (stack.is(ItemTags.STONE_BRICKS) || stack.is(ItemTags.WALLS)
                    || (item instanceof BlockItem && stack.is(Tags.Items.STONE))) {
                return "stonemason";
            }
            if (stack.isEdible()) {
                return "cook";
            }
            var key = ForgeRegistries.ITEMS.getKey(item);
            if (key != null && "minecolonies".equals(key.getNamespace()) && key.getPath().startsWith("blockhut")) {
                return "sawmill";
            }
        }

        String lower = fallbackText != null ? fallbackText.toLowerCase(Locale.ROOT) : "";
        if (lower.contains("shovel") || lower.contains("pelle")
                || lower.contains("axe") || lower.contains("hache")
                || lower.contains("pickaxe") || lower.contains("pioche")
                || lower.contains("hoe") || lower.contains("houe")
                || lower.contains("sword") || lower.contains("épée")
                || lower.contains("helmet") || lower.contains("chestplate")
                || lower.contains("leggings") || lower.contains("boots")) {
            return "blacksmith";
        }
        if (lower.contains("bow") || lower.contains("arc") || lower.contains("arrow") || lower.contains("flèche")) {
            return "fletcher";
        }
        if (lower.contains("ingot") || lower.contains("lingot")) {
            return "smeltery";
        }
        if (lower.contains("plank") || lower.contains("planche") || lower.contains("door") || lower.contains("porte")) {
            return "sawmill";
        }
        if (lower.contains("brick") || lower.contains("brique") || lower.contains("wall") || lower.contains("muret")) {
            return "stonemason";
        }
        if (lower.contains("bread") || lower.contains("pain") || lower.contains("food") || lower.contains("nourriture")) {
            return "cook";
        }
        return null;
    }

    public static boolean hasBuildingKey(IColony colony, String artisanKey) {
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null) continue;
            String s = b.getSchematicName() != null ? b.getSchematicName().toLowerCase(Locale.ROOT) : "";
            if (s.contains(artisanKey)) {
                return true;
            }
        }
        return false;
    }

    public static List<ChainRecommendation> analyze(IColony colony, GovernorTools.ToolSet tools) {
        List<ChainRecommendation> recs = new ArrayList<>();
        Set<String> seenArtisans = new HashSet<>();
        List<ColonyDiagnostics.LocatedBlocker> blockers =
                ColonyDiagnostics.inspectLocatedBlockers(colony, tools.maxBlockedScan());

        for (ColonyDiagnostics.LocatedBlocker lb : blockers) {
            String desc = lb.itemDescription().getString();
            Item resolved = resolveItemFromDescription(desc);
            String artisanKey = artisanKeyForItem(resolved, desc);
            if (artisanKey == null || seenArtisans.contains(artisanKey)) {
                continue;
            }
            if (!hasBuildingKey(colony, artisanKey)) {
                seenArtisans.add(artisanKey);
                var spec = BlueprintArchitect.specForKey(artisanKey);
                Block artisanBlock = spec != null ? spec.resolveBlock() : null;
                boolean locked = artisanBlock != null && !BlueprintArchitect.isUnlockedByResearch(colony, artisanBlock);
                recs.add(new ChainRecommendation(
                        artisanKey,
                        desc,
                        resolved,
                        lb.buildingName().getString(),
                        locked
                ));
            }
        }
        return recs;
    }
}
