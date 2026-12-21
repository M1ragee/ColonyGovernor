package com.mirage.colonygovernor.core;

import com.minecolonies.api.IMinecoloniesAPI;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.IBuildingModule;
import com.minecolonies.api.colony.buildings.modules.ICraftingBuildingModule;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.crafting.IGenericRecipe;
import com.minecolonies.api.crafting.IRecipeManager;
import com.minecolonies.api.crafting.IRecipeStorage;
import com.mirage.colonygovernor.ColonyGovernorMod;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pont dynamique d'apprentissage des recettes (v1.0) :
 * - Recherche les recettes Minecraft (Crafting/Smelting) et MineColonies (ICompatibilityManager).
 * - Trouve un module ICraftingBuildingModule compatible deja construit dans la colonie.
 * - Verifie si la recette est deja connue (getFirstRecipe) et s'il reste un slot libre (canRecipeBeAdded).
 * - Cree/enregistre le IRecipeStorage via adaptateur reflectif cache et appelle module.addRecipe(token).
 */
public final class RecipeTeachingManager {

    public record TeachCandidate(
            BlockPos buildingPos,
            String buildingName,
            String moduleId,
            Item outputItem,
            String outputName,
            boolean needsUpgrade,
            int currentLevel,
            IToken<?> token
    ) {
    }

    private static volatile boolean REFLECT_INIT = false;
    private static volatile Method COMPAT_GET_RECIPES = null;
    private static volatile Method RECIPE_MGR_CHECK_OR_ADD = null;
    private static volatile Method STORAGE_BUILDER_METHOD = null;
    private static volatile Constructor<?> ITEM_STORAGE_CTOR = null;
    private static volatile Class<?> ITEM_STORAGE_CLASS = null;
    private static volatile boolean LOGGED_UNAVAILABLE = false;

    private static final Map<String, List<IGenericRecipe>> COMPAT_CACHE = new ConcurrentHashMap<>();

    private RecipeTeachingManager() {
    }

    public static void resetCache() {
        COMPAT_CACHE.clear();
    }

    private static void initReflection() {
        if (REFLECT_INIT) return;
        REFLECT_INIT = true;
        try {
            ITEM_STORAGE_CLASS = Class.forName("com.minecolonies.api.crafting.ItemStorage");
            ITEM_STORAGE_CTOR = ITEM_STORAGE_CLASS.getConstructor(ItemStack.class);
        } catch (ReflectiveOperationException e) {
            try {
                if (ITEM_STORAGE_CLASS != null) {
                    ITEM_STORAGE_CTOR = ITEM_STORAGE_CLASS.getConstructor(ItemStack.class, int.class);
                }
            } catch (ReflectiveOperationException ignored) {
            }
        }

        try {
            Class<?> rsClass = Class.forName("com.minecolonies.api.crafting.RecipeStorage");
            for (Method m : rsClass.getMethods()) {
                if (m.getName().equals("builder") && m.getParameterCount() == 0) {
                    STORAGE_BUILDER_METHOD = m;
                    break;
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }

        try {
            var mgr = IMinecoloniesAPI.getInstance().getColonyManager();
            if (mgr != null && mgr.getCompatibilityManager() != null) {
                for (Method m : mgr.getCompatibilityManager().getClass().getMethods()) {
                    if (m.getParameterCount() == 0 && Collection.class.isAssignableFrom(m.getReturnType())
                            && m.getName().toLowerCase(Locale.ROOT).contains("recipe")) {
                        COMPAT_GET_RECIPES = m;
                        break;
                    }
                }
            }
            if (mgr != null && mgr.getRecipeManager() != null) {
                for (Method m : mgr.getRecipeManager().getClass().getMethods()) {
                    if (m.getParameterCount() == 1
                            && IRecipeStorage.class.isAssignableFrom(m.getParameterTypes()[0])
                            && IToken.class.isAssignableFrom(m.getReturnType())) {
                        RECIPE_MGR_CHECK_OR_ADD = m;
                        break;
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
    }

    /** Cherche si un artisan construit dans la colonie peut apprendre la recette produisant targetItem. */
    public static Optional<TeachCandidate> findTeachCandidate(IColony colony, ServerLevel level, Item targetItem) {
        if (colony == null || level == null || targetItem == null) {
            return Optional.empty();
        }
        initReflection();

        ItemStack targetStack = new ItemStack(targetItem);
        String expectedArtisan = ProductionChainAnalyzer.artisanKeyForItem(targetItem, targetItem.getDescription().getString());

        // 1. Verifie d'abord si un artisan bati connait DEJA la recette
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null || !b.isBuilt()) continue;
            for (IBuildingModule mod : b.getModules()) {
                if (mod instanceof ICraftingBuildingModule craftMod) {
                    if (craftMod.getFirstRecipe(targetStack) != null) {
                        return Optional.empty(); // Deja connue
                    }
                }
            }
        }

        // 2. Cherche la recette compat / vanilla
        IGenericRecipe matchedGeneric = findGenericRecipeFor(targetItem);
        Recipe<?> vanillaRecipe = findVanillaRecipeFor(level, targetItem);
        if (matchedGeneric == null && vanillaRecipe == null) {
            return Optional.empty();
        }

        // 3. Parcourt les modules de craft construits pour trouver le bon artisan
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null || !b.isBuilt()) continue;
            String schematic = b.getSchematicName() != null ? b.getSchematicName().toLowerCase(Locale.ROOT) : "";

            for (IBuildingModule mod : b.getModules()) {
                if (!(mod instanceof ICraftingBuildingModule craftMod)) {
                    continue;
                }
                boolean compatible = false;
                if (matchedGeneric != null) {
                    try {
                        compatible = craftMod.isRecipeCompatible(matchedGeneric);
                    } catch (RuntimeException ignored) {
                    }
                }
                if (!compatible && expectedArtisan != null && schematic.contains(expectedArtisan)) {
                    compatible = true;
                }
                if (!compatible) {
                    continue;
                }

                IToken<?> token = buildAndRegisterToken(colony, level, targetStack, matchedGeneric, vanillaRecipe);
                if (token == null) {
                    if (!LOGGED_UNAVAILABLE) {
                        LOGGED_UNAVAILABLE = true;
                        ColonyGovernorMod.LOGGER.info(
                                "[Colony Governor] RecipeStorage reflective adapter unavailable; check MineColonies RecipeStorage/IRecipeManager methods.");
                    }
                    return Optional.empty();
                }

                boolean canAdd = craftMod.canRecipeBeAdded(token);
                String bName = ColonyFacade.buildingDisplayName(b).getString();
                String outName = targetItem.getDescription().getString();
                return Optional.of(new TeachCandidate(
                        b.getPosition(),
                        bName,
                        craftMod.getId(),
                        targetItem,
                        outName,
                        !canAdd,
                        b.getBuildingLevel(),
                        token
                ));
            }
        }
        return Optional.empty();
    }

    /** Enseigne la recette au module de l'artisan et recompense le Gouverneur en XP. */
    public static int teach(IColony colony, TeachCandidate candidate) {
        if (colony == null || candidate == null || candidate.needsUpgrade() || candidate.token() == null) {
            return 0;
        }
        IBuilding b = colony.getServerBuildingManager().getBuildings().get(candidate.buildingPos());
        if (b == null || !b.isBuilt()) {
            return 0;
        }
        for (IBuildingModule mod : b.getModules()) {
            if (mod instanceof ICraftingBuildingModule craftMod && candidate.moduleId().equals(craftMod.getId())) {
                if (craftMod.getFirstRecipe(new ItemStack(candidate.outputItem())) != null) {
                    return 0;
                }
                if (!craftMod.canRecipeBeAdded(candidate.token())) {
                    return 0;
                }
                if (craftMod.addRecipe(candidate.token())) {
                    craftMod.markDirty();
                    b.markDirty();
                    ColonyFacade.rewardGovernorXp(colony, 10.0);
                    return 1;
                }
            }
        }
        return 0;
    }

    private static IGenericRecipe findGenericRecipeFor(Item targetItem) {
        var mgr = IMinecoloniesAPI.getInstance().getColonyManager();
        if (mgr == null || mgr.getCompatibilityManager() == null || COMPAT_GET_RECIPES == null) {
            return null;
        }
        List<IGenericRecipe> all = COMPAT_CACHE.computeIfAbsent("all", k -> {
            List<IGenericRecipe> list = new ArrayList<>();
            try {
                Object raw = COMPAT_GET_RECIPES.invoke(mgr.getCompatibilityManager());
                if (raw instanceof Collection<?> col) {
                    for (Object o : col) {
                        if (o instanceof IGenericRecipe gr) list.add(gr);
                    }
                }
            } catch (ReflectiveOperationException ignored) {
            }
            return list;
        });

        for (IGenericRecipe gr : all) {
            ItemStack out = gr.getPrimaryOutput();
            if (out != null && !out.isEmpty() && out.is(targetItem)) {
                return gr;
            }
        }
        return null;
    }

    private static Recipe<?> findVanillaRecipeFor(ServerLevel level, Item targetItem) {
        for (CraftingRecipe r : level.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING)) {
            ItemStack out = r.getResultItem(level.registryAccess());
            if (!out.isEmpty() && out.is(targetItem)) {
                return r;
            }
        }
        for (var r : level.getRecipeManager().getAllRecipesFor(RecipeType.SMELTING)) {
            ItemStack out = r.getResultItem(level.registryAccess());
            if (!out.isEmpty() && out.is(targetItem)) {
                return r;
            }
        }
        return null;
    }

    private static IToken<?> buildAndRegisterToken(
            IColony colony,
            ServerLevel level,
            ItemStack targetStack,
            IGenericRecipe generic,
            Recipe<?> vanilla
    ) {
        if (STORAGE_BUILDER_METHOD == null || RECIPE_MGR_CHECK_OR_ADD == null || ITEM_STORAGE_CTOR == null) {
            return null;
        }
        var mgr = IMinecoloniesAPI.getInstance().getColonyManager();
        IRecipeManager rm = mgr != null ? mgr.getRecipeManager() : null;
        if (rm == null) {
            return null;
        }

        try {
            List<Object> inputs = new ArrayList<>();
            int gridSize = 3;
            ItemStack output = targetStack.copy();
            Block intermediate = Blocks.AIR;
            ResourceLocation source = null;

            if (vanilla != null) {
                output = vanilla.getResultItem(level.registryAccess()).copy();
                source = vanilla.getId();
                if (vanilla instanceof ShapedRecipe sr) {
                    gridSize = Math.max(sr.getWidth(), sr.getHeight()) <= 2 ? 2 : 3;
                } else {
                    gridSize = vanilla.getIngredients().size() <= 4 ? 2 : 3;
                }
                for (Ingredient ing : vanilla.getIngredients()) {
                    if (ing == null || ing.isEmpty()) continue;
                    ItemStack[] opts = ing.getItems();
                    if (opts.length > 0 && !opts[0].isEmpty()) {
                        inputs.add(newItemStorage(opts[0]));
                    }
                }
                if (vanilla.getType() == RecipeType.SMELTING) {
                    intermediate = Blocks.FURNACE;
                }
            } else if (generic != null) {
                output = generic.getPrimaryOutput().copy();
                gridSize = Math.max(1, Math.min(3, generic.getGridSize()));
                intermediate = generic.getIntermediate() != null ? generic.getIntermediate() : Blocks.AIR;
                source = generic.getRecipeId();
                for (List<ItemStack> slotOpts : generic.getInputs()) {
                    if (slotOpts != null && !slotOpts.isEmpty() && !slotOpts.get(0).isEmpty()) {
                        inputs.add(newItemStorage(slotOpts.get(0)));
                    }
                }
            }

            if (inputs.isEmpty() || output.isEmpty()) {
                return null;
            }

            Object builder = STORAGE_BUILDER_METHOD.invoke(null);
            Class<?> bc = builder.getClass();
            invokeBuilder(bc, builder, "withInputs", inputs);
            invokeBuilder(bc, builder, "withPrimaryOutput", output);
            invokeBuilder(bc, builder, "withGridSize", gridSize);
            invokeBuilder(bc, builder, "withIntermediate", intermediate);
            if (source != null) {
                invokeBuilder(bc, builder, "withRecipeId", source);
            }
            Object storage = bc.getMethod("build").invoke(builder);
            if (storage instanceof IRecipeStorage rs) {
                Object token = RECIPE_MGR_CHECK_OR_ADD.invoke(rm, rs);
                if (token instanceof IToken<?> t) {
                    return t;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            ColonyGovernorMod.LOGGER.debug("[Colony Governor] Could not build RecipeStorage for {}", targetStack, e);
        }
        return null;
    }

    private static Object newItemStorage(ItemStack stack) throws ReflectiveOperationException {
        if (ITEM_STORAGE_CTOR.getParameterCount() == 1) {
            return ITEM_STORAGE_CTOR.newInstance(stack.copy());
        }
        return ITEM_STORAGE_CTOR.newInstance(stack.copy(), Math.max(1, stack.getCount()));
    }

    private static void invokeBuilder(Class<?> bc, Object builder, String name, Object arg) {
        for (Method m : bc.getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == 1) {
                try {
                    m.invoke(builder, arg);
                    return;
                } catch (ReflectiveOperationException | IllegalArgumentException ignored) {
                }
            }
        }
    }
}
