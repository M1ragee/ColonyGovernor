package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.ITownHall;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.minecolonies.api.colony.requestsystem.manager.IRequestManager;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.requestable.IConcreteDeliverable;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import com.minecolonies.api.colony.requestsystem.requestable.Tool;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.core.colony.buildings.utils.BuildingBuilderResource;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingBuilder;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.core.GovernorWorkshopQueue.CraftPlan;
import com.mirage.colonygovernor.core.GovernorWorkshopQueue.WorkshopTask;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.DiggerItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Moteur Atelier de Depart & Livraison Directe (v1.6.3) :
 * - Livraisons & crafts jusqu'a 64 items en une seule course (repond aux requetes completes).
 * - Deduplication : calcule effectiveAvailable = max(res.getAvailable(), countPhysicalItemInBuilding)
 *   pour ne jamais relivrer des blocs deja deposes dans le coffre de la Cabane de Batisseur.
 * - Passe en priorite par GovernorRequestResolver (tryClaimOpenRequest) pour que la colonne
 *   Repondeur affiche "Gouverneur" au lieu de "Player".
 * - Reconcilie les requetes doublons ouvertes pour des items deja livres recemment par le Gouverneur.
 */
public final class StarterWorkshopPolicy implements GovernorPolicy {

    private static final int MAX_PRE_SUPPLIES_PER_CYCLE = 3;
    private static final int MAX_CRAFT_DEPTH = 4;
    private static final int MAX_BLOCKS_PER_DELIVERY = 64;
    private static final long ACTION_COOLDOWN_TICKS = 20L * 12L;

    private static final List<Item> STARTER_TOOLS = List.of(
            Items.STONE_SHOVEL, Items.STONE_PICKAXE, Items.STONE_AXE, Items.STONE_HOE, Items.STONE_SWORD,
            Items.WOODEN_SHOVEL, Items.WOODEN_PICKAXE, Items.WOODEN_AXE, Items.WOODEN_HOE, Items.WOODEN_SWORD,
            Items.FISHING_ROD, Items.SHEARS, Items.BOW, Items.FLINT_AND_STEEL
    );

    private static final Map<String, Long> COOLDOWNS = new ConcurrentHashMap<>();
    private static volatile RecipeManager CACHED_RECIPE_MANAGER = null;
    private static volatile Map<Item, List<CraftingRecipe>> RECIPES_BY_OUTPUT = Map.of();

    public static void resetAll() {
        COOLDOWNS.clear();
        CACHED_RECIPE_MANAGER = null;
        RECIPES_BY_OUTPUT = Map.of();
    }

    @Override
    public String id() {
        return "starter_workshop";
    }

    // =========================================================================
    // API UTILISEE PAR GovernorRequestResolver (repondeur officiel "Gouverneur")
    // =========================================================================


    private static Map<Item, Integer> availableUnreservedSnapshot(IColony colony) {
        Map<Item, Integer> snap = new HashMap<>(GovernorTools.storageSnapshot(colony));
        Map<Item, Integer> reserved = GovernorWorkshopQueue.reservedRawInputs(colony);
        for (Map.Entry<Item, Integer> e : reserved.entrySet()) {
            int cur = snap.getOrDefault(e.getKey(), 0);
            int left = Math.max(0, cur - e.getValue());
            if (left > 0) {
                snap.put(e.getKey(), left);
            } else {
                snap.remove(e.getKey());
            }
        }
        return snap;
    }

    /**
     * Auto-craft d'un bloc de hutte MineColonies (ex. Cabane de Mineur, Bucheron, Entrepot, Maison...)
     * lorsque le Gouverneur est en AUTO et dispose d'une Table de craft et des materiaux bruts.
     * Reserve 1 structurize:sceptergold afin de ne jamais consommer le seul Outil Batir du joueur.
     * Retourne true si la hutte est deja en cours de craft ou vient d'etre mise en file.
     */
    public static boolean tryScheduleHutCraft(IColony colony, Item hutItem) {
        if (colony == null || hutItem == null || !(colony.getWorld() instanceof ServerLevel level)) {
            return false;
        }
        if (RaidCrisisManager.isUnderRaid(colony)
                || com.mirage.colonygovernor.GovernorManager.getLevel(colony) != AutonomyLevel.AUTO) {
            return false;
        }
        if (GovernorConfig.SERVER_SPEC.isLoaded() && !GovernorConfig.SERVER.enableStarterWorkshop.get()) {
            return false;
        }
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(hutItem);
        if (id == null || !"minecolonies".equals(id.getNamespace()) || !id.getPath().startsWith("blockhut")) {
            return false;
        }
        if (GovernorTools.countItem(colony, hutItem) >= 1) {
            return false;
        }
        if (GovernorWorkshopQueue.hasAnyTaskForItem(colony, hutItem)) {
            return true;
        }
        if (!GovernorTools.inspect(colony).hasCraftingTable()) {
            return false;
        }
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null) {
            return false;
        }

        Map<Item, Integer> storageSnap = availableUnreservedSnapshot(colony);
        if (storageSnap.isEmpty()) {
            return false;
        }
        CraftPlan plan = planCraft(hutItem, 1, storageSnap, getRecipeIndex(level), level.registryAccess(), true, true);
        if (plan == null) {
            return false;
        }

        long now = ColonyFacade.gameTime(colony);
        Component thName = ColonyFacade.buildingDisplayName(th);
        WorkshopTask task = new WorkshopTask(
                null, th.getPosition(), thName, hutItem, plan.producedCount(),
                true, plan, null, now, false, true);
        boolean enqueued = GovernorWorkshopQueue.enqueue(colony, task);
        if (enqueued) {
            NotificationInbox.push(colony, "hut_craft_start:" + id.getPath(),
                    Component.translatable("com.colonygovernor.msg.hut_craft_started",
                            colony.getName(), hutItem.getDescription()));
            GovernorWorkshopQueue.setLiveActivity(colony,
                    Component.translatable("com.colonygovernor.activity.crafting_hut", 1, hutItem.getDescription()));
        }
        return enqueued;
    }

    public static boolean canFulfillRequest(IColony colony, IRequest<?> request) {
        return createTaskForRequest(colony, request) != null;
    }

    public static WorkshopTask createTaskForRequest(IColony colony, IRequest<?> request) {
        if (colony == null || request == null || !(colony.getWorld() instanceof ServerLevel level)) {
            return null;
        }
        if (!(request.getRequest() instanceof IDeliverable deliverable)) {
            return null;
        }
        if (deliverable instanceof Tool toolReq && toolReq.isArmor()) {
            return null;
        }
        IBuilding target = GovernorRequestResolver.findRequesterBuilding(colony, request);
        if (target == null || target instanceof ITownHall || target instanceof IWareHouse) {
            return null;
        }

        long now = ColonyFacade.gameTime(colony);
        Component bName = ColonyFacade.buildingDisplayName(target);
        BlockPos bPos = target.getPosition();
        int want = Math.min(MAX_BLOCKS_PER_DELIVERY, Math.max(1, deliverable.getCount()));

        // 0. RECONCILIATION : si le Gouverneur vient juste de deposer ces items dans la hutte du Batisseur,
        //    reclamer et clore immediatement la requete doublon SANS reprendre de stock!
        if (target instanceof BuildingBuilder) {
            Item coveredItem = GovernorWorkshopQueue.findRecentDeliveryCover(colony, target, deliverable, want);
            if (coveredItem != null) {
                return new WorkshopTask(request.getId(), bPos, bName, coveredItem, want,
                        false, null, null, now, true);
            }
        }

        ColonyDiagnostics.CourierReport courierDiag = ColonyDiagnostics.inspectCouriers(colony);
        boolean noCouriersYet = courierDiag.staffedCouriers() == 0;
        boolean couriersOverloaded = courierDiag.isOverloaded();
        boolean isBuilder = ColonyFacade.isBuilderBuilding(target);
        boolean hasBench = GovernorTools.inspect(colony).hasCraftingTable();

        boolean hasBlacksmith = ColonyFacade.countBuiltByKey(colony, "blacksmith") > 0;
        boolean hasSawmill = ColonyFacade.countBuiltByKey(colony, "sawmill") > 0;
        boolean hasStonemason = ColonyFacade.countBuiltByKey(colony, "stonemason") > 0;

        Map<Item, Integer> storageSnap = availableUnreservedSnapshot(colony);

        // 1. LIVRAISON DIRECTE UNIVERSELLE (Stack, MinimumStack, StackList, Tag, Tool, Food, Burnable...)
        if (deliverable instanceof Tool toolReq) {
            boolean canDirectTool = noCouriersYet || isBuilder
                    || GovernorTools.countTownHallMatching(colony, toolReq::matches) > 0;
            int unreservedTools = GovernorTools.countUnreservedCleanMatching(
                    colony,
                    toolReq::matches,
                    GovernorWorkshopQueue.reservedRawInputs(colony),
                    GovernorWorkshopQueue.pendingDirectMatchers(colony));
            if (canDirectTool && unreservedTools > 0) {
                return new WorkshopTask(request.getId(), bPos, bName, null, 1,
                        false, null, toolReq::matches, now);
            }
        } else if (!storageSnap.isEmpty()) {
            for (Map.Entry<Item, Integer> entry : storageSnap.entrySet()) {
                Item item = entry.getKey();
                int inStock = entry.getValue();
                if (inStock <= 0) continue;
                ItemStack testStack = new ItemStack(item, 1);
                if (!deliverable.matches(testStack)) continue;

                boolean canDirect = noCouriersYet || (couriersOverloaded && isBuilder) || isBuilder
                        || GovernorTools.countTownHallItem(colony, item) > 0;
                if (canDirect && GovernorTools.canAcceptItem(colony, target, testStack)) {
                    return new WorkshopTask(request.getId(), bPos, bName, item, Math.min(want, inStock),
                            false, null, null, now);
                }
            }
        }

        // 2. CRAFT SURVIE AVEC TABLE DE CRAFT
        if (!hasBench || storageSnap.isEmpty()) {
            return null;
        }
        Map<Item, List<CraftingRecipe>> recipes = getRecipeIndex(level);
        RegistryAccess regAccess = level.registryAccess();

        Set<Item> craftCandidates = collectCraftCandidates(request, deliverable);
        for (Item candidate : craftCandidates) {
            if (candidate == null) continue;
            ItemStack probe = new ItemStack(candidate, 1);
            if (!deliverable.matches(probe)) continue;
            if (!isStarterCraftAllowed(candidate, hasBlacksmith, hasSawmill, hasStonemason)) continue;
            if (!GovernorTools.canAcceptItem(colony, target, probe)) continue;

            int targetQty = deliverable instanceof Tool ? 1 : want;
            CraftPlan plan = planCraft(candidate, targetQty, storageSnap, recipes, regAccess, false, false);
            if (plan != null) {
                return new WorkshopTask(request.getId(), bPos, bName, candidate, plan.producedCount(),
                        true, plan, null, now);
            }
        }

        return null;
    }

    private static Set<Item> collectCraftCandidates(IRequest<?> request, IDeliverable deliverable) {
        Set<Item> candidates = new LinkedHashSet<>();
        if (deliverable instanceof Tool toolReq) {
            for (Item t : STARTER_TOOLS) {
                if (toolReq.matches(new ItemStack(t, 1))) {
                    candidates.add(t);
                }
            }
            return candidates;
        }
        if (deliverable instanceof IConcreteDeliverable concrete) {
            try {
                List<ItemStack> reqItems = concrete.getRequestedItems();
                if (reqItems != null) {
                    for (ItemStack st : reqItems) {
                        if (st != null && !st.isEmpty()) {
                            candidates.add(st.getItem());
                        }
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        try {
            List<ItemStack> display = request.getDisplayStacks();
            if (display != null) {
                for (ItemStack st : display) {
                    if (st != null && !st.isEmpty()) {
                        candidates.add(st.getItem());
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return candidates;
    }

    // =========================================================================
    // POLICY : Pre-approvisionnement Batisseur + Diagnostic Atelier clair
    // =========================================================================

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        if (colony == null || RaidCrisisManager.isUnderRaid(colony)
                || !(colony.getWorld() instanceof ServerLevel level)) {
            return List.of();
        }
        if (GovernorConfig.SERVER_SPEC.isLoaded() && !GovernorConfig.SERVER.enableStarterWorkshop.get()) {
            GovernorWorkshopQueue.setWorkshopDiagnostic(colony, Component.empty());
            return List.of();
        }

        ColonyDiagnostics.CourierReport courierDiag = ColonyDiagnostics.inspectCouriers(colony);
        boolean noCouriersYet = courierDiag.staffedCouriers() == 0;
        boolean couriersOverloaded = courierDiag.isOverloaded();
        boolean hasBench = GovernorTools.inspect(colony).hasCraftingTable();

        boolean hasBlacksmith = ColonyFacade.countBuiltByKey(colony, "blacksmith") > 0;
        boolean hasSawmill = ColonyFacade.countBuiltByKey(colony, "sawmill") > 0;
        boolean hasStonemason = ColonyFacade.countBuiltByKey(colony, "stonemason") > 0;

        Map<Item, Integer> storageSnap = availableUnreservedSnapshot(colony);
        Map<Item, List<CraftingRecipe>> recipeIndex = hasBench ? getRecipeIndex(level) : Map.of();
        RegistryAccess regAccess = level.registryAccess();
        long now = ColonyFacade.gameTime(colony);
        String colKey = ColonyFacade.keyOf(colony);

        List<GovernorAction> actions = new ArrayList<>();
        Set<String> plannedKeys = new HashSet<>();
        Component firstDiagnostic = Component.empty();

        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (actions.size() >= MAX_PRE_SUPPLIES_PER_CYCLE) break;
            if (!(b instanceof BuildingBuilder bb) || !bb.hasWorkOrder() || bb.getAllAssignedCitizen().isEmpty()) {
                continue;
            }
            Map<String, BuildingBuilderResource> needed;
            try {
                needed = bb.getNeededResources();
            } catch (RuntimeException e) {
                continue;
            }
            if (needed == null || needed.isEmpty()) {
                continue;
            }
            BlockPos bPos = bb.getPosition();
            Component bName = ColonyFacade.buildingDisplayName(bb);

            for (BuildingBuilderResource res : needed.values()) {
                if (actions.size() >= MAX_PRE_SUPPLIES_PER_CYCLE) break;
                if (res == null) continue;
                ItemStack resStack = res.getItemStack();
                if (resStack == null || resStack.isEmpty()) {
                    continue;
                }
                Item targetItem = resStack.getItem();

                // Evite de relivrer des blocs deja presents dans le coffre de la Cabane de Batisseur
                int inBuilding = GovernorTools.countPhysicalItemInBuilding(colony, bb, targetItem);
                int effectiveAvailable = Math.max(res.getAvailable(), inBuilding);
                int missing = Math.max(0, res.getAmount() - effectiveAvailable - res.getAmountInDelivery());
                if (missing <= 0) {
                    continue;
                }
                if (!GovernorTools.canAcceptItem(colony, bb, new ItemStack(targetItem, 1))) {
                    continue;
                }
                if (GovernorWorkshopQueue.hasTaskForBuildingAndItem(colony, bPos, targetItem)) {
                    continue;
                }

                // PRIORITE : si le Batisseur a deja une requete ouverte pour cet item,
                // la reclamer via GovernorRequestResolver pour afficher "Gouverneur" en Repondeur!
                if (GovernorRequestResolver.tryClaimOpenRequest(colony, bb, targetItem)) {
                    continue;
                }

                int want = Math.min(MAX_BLOCKS_PER_DELIVERY, missing);
                String cdKey = colKey + "#b#" + bPos.asLong() + "#" + ForgeRegistries.ITEMS.getKey(targetItem);
                if (!plannedKeys.add(cdKey) || isOnCooldown(cdKey, now)) {
                    continue;
                }

                int inStock = storageSnap.getOrDefault(targetItem, 0);
                boolean canDirect = noCouriersYet || couriersOverloaded
                        || GovernorTools.countTownHallItem(colony, targetItem) > 0;
                if (inStock > 0 && canDirect) {
                    int finalQty = Math.min(want, inStock);
                    int leftAfter = inStock - finalQty;
                    if (leftAfter > 0) storageSnap.put(targetItem, leftAfter);
                    else storageSnap.remove(targetItem);
                    actions.add(new GovernorAction(
                            id(),
                            "deliver:" + bPos.asLong() + ":" + ForgeRegistries.ITEMS.getKey(targetItem),
                            Component.translatable("com.colonygovernor.policy.workshop_deliver_summary",
                                    finalQty, targetItem.getDescription(), bName),
                            Component.translatable("com.colonygovernor.policy.workshop_deliver_title",
                                    finalQty, targetItem.getDescription()),
                            Component.translatable("com.colonygovernor.policy.workshop_target", bName),
                            Component.translatable("com.colonygovernor.policy.workshop_deliver_why"),
                            93,
                            c -> {
                                COOLDOWNS.put(cdKey, ColonyFacade.gameTime(c));
                                boolean ok = GovernorWorkshopQueue.enqueue(c, new WorkshopTask(
                                        null, bPos, bName, targetItem, finalQty, false, null, null, ColonyFacade.gameTime(c)));
                                return ok ? 1 : 0;
                            }
                    ));
                    continue;
                }

                boolean craftAllowed = isStarterCraftAllowed(targetItem, hasBlacksmith, hasSawmill, hasStonemason);
                if (craftAllowed) {
                    if (!hasBench) {
                        if (firstDiagnostic.getString().isBlank()) {
                            firstDiagnostic = Component.translatable("com.colonygovernor.activity.need_bench", targetItem.getDescription());
                        }
                        continue;
                    }
                    CraftPlan plan = planCraft(targetItem, want, storageSnap, recipeIndex, regAccess, false, false);
                    if (plan != null) {
                        for (Map.Entry<Item, Integer> used : plan.rawInputs().entrySet()) {
                            int cur = storageSnap.getOrDefault(used.getKey(), 0);
                            int left = Math.max(0, cur - used.getValue());
                            if (left > 0) storageSnap.put(used.getKey(), left);
                            else storageSnap.remove(used.getKey());
                        }
                        CraftPlan finalPlan = plan;
                        actions.add(new GovernorAction(
                                id(),
                                "craft:" + bPos.asLong() + ":" + ForgeRegistries.ITEMS.getKey(targetItem),
                                Component.translatable("com.colonygovernor.policy.workshop_craft_summary",
                                        finalPlan.producedCount(), targetItem.getDescription(), bName),
                                Component.translatable("com.colonygovernor.policy.workshop_craft_title",
                                        finalPlan.producedCount(), targetItem.getDescription()),
                                Component.translatable("com.colonygovernor.policy.workshop_target", bName),
                                Component.translatable("com.colonygovernor.policy.workshop_craft_why"),
                                92,
                                c -> {
                                    COOLDOWNS.put(cdKey, ColonyFacade.gameTime(c));
                                    boolean ok = GovernorWorkshopQueue.enqueue(c, new WorkshopTask(
                                            null, bPos, bName, targetItem, finalPlan.producedCount(),
                                            true, finalPlan, null, ColonyFacade.gameTime(c)));
                                    return ok ? 1 : 0;
                                }
                        ));
                    } else if (firstDiagnostic.getString().isBlank()) {
                        firstDiagnostic = Component.translatable("com.colonygovernor.activity.need_mats", targetItem.getDescription());
                    }
                }
            }
        }

        if (firstDiagnostic.getString().isBlank() && actions.isEmpty()) {
            firstDiagnostic = diagnoseBlockedPlayerRequest(colony, hasBench, hasBlacksmith, hasSawmill, hasStonemason);
        }
        GovernorWorkshopQueue.setWorkshopDiagnostic(colony, firstDiagnostic);
        return actions;
    }

    private static Component diagnoseBlockedPlayerRequest(
            IColony colony, boolean hasBench, boolean hasBlacksmith, boolean hasSawmill, boolean hasStonemason) {
        IRequestManager rm = colony.getRequestManager();
        if (rm == null || rm.getPlayerResolver() == null) return Component.empty();
        try {
            for (IToken<?> tok : rm.getPlayerResolver().getAllAssignedRequests()) {
                IRequest<?> req = rm.getRequestForToken(tok);
                if (req == null || !(req.getRequest() instanceof IDeliverable deliv)) continue;
                if (deliv instanceof Tool && !hasBlacksmith) {
                    return hasBench
                            ? Component.translatable("com.colonygovernor.activity.need_mats", req.getShortDisplayString())
                            : Component.translatable("com.colonygovernor.activity.need_bench", req.getShortDisplayString());
                }
                for (Item it : collectCraftCandidates(req, deliv)) {
                    if (isStarterCraftAllowed(it, hasBlacksmith, hasSawmill, hasStonemason)) {
                        return hasBench
                                ? Component.translatable("com.colonygovernor.activity.need_mats", it.getDescription())
                                : Component.translatable("com.colonygovernor.activity.need_bench", it.getDescription());
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return Component.empty();
    }

    private static boolean isOnCooldown(String key, long now) {
        long last = COOLDOWNS.getOrDefault(key, -ACTION_COOLDOWN_TICKS);
        return now - last < ACTION_COOLDOWN_TICKS;
    }

    private static boolean isStarterCraftAllowed(Item item, boolean hasBlacksmith, boolean hasSawmill, boolean hasStonemason) {
        if (item == null || item instanceof ArmorItem) {
            return false;
        }
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(item);
        if (id == null) {
            return false;
        }
        if ("minecolonies".equals(id.getNamespace()) && id.getPath().startsWith("blockhut")) {
            return false;
        }
        String path = id.getPath().toLowerCase(Locale.ROOT);

        if (STARTER_TOOLS.contains(item)) {
            return !hasBlacksmith;
        }
        if (item instanceof DiggerItem || item instanceof SwordItem) {
            return false;
        }

        if (item == Items.TORCH || item == Items.STICK || item == Items.CRAFTING_TABLE
                || item == Items.FURNACE || item == Items.LADDER || item == Items.CHEST
                || item == Items.BARREL || item == Items.CAMPFIRE || item == Items.LANTERN
                || item == Items.COMPOSTER || item == Items.FLOWER_POT || item == Items.GLASS_PANE
                || item == Items.BOOKSHELF || item == Items.ITEM_FRAME || item == Items.BREAD
                || item == Items.PAPER || item == Items.BOOK || path.endsWith("_bed")
                || path.endsWith("_carpet") || path.endsWith("_wool")) {
            return true;
        }

        if (path.endsWith("_planks")) {
            return true;
        }
        if (isWoodCraftPath(path)) {
            return !hasSawmill;
        }
        if (isStoneCraftPath(path)) {
            return !hasStonemason;
        }
        return false;
    }

    private static boolean isWoodCraftPath(String path) {
        boolean woodPrefix = path.contains("oak_") || path.contains("spruce_") || path.contains("birch_")
                || path.contains("jungle_") || path.contains("acacia_") || path.contains("dark_oak_")
                || path.contains("mangrove_") || path.contains("cherry_") || path.contains("bamboo_")
                || path.contains("crimson_") || path.contains("warped_") || path.contains("wooden_");
        if (!woodPrefix) return false;
        return path.endsWith("_stairs") || path.endsWith("_slab") || path.endsWith("_fence")
                || path.endsWith("_fence_gate") || path.endsWith("_door") || path.endsWith("_trapdoor")
                || path.endsWith("_button") || path.endsWith("_pressure_plate") || path.endsWith("_sign")
                || path.endsWith("_wood") || path.endsWith("_planks");
    }

    private static boolean isStoneCraftPath(String path) {
        boolean stonePrefix = path.contains("cobblestone") || path.contains("stone_brick")
                || path.startsWith("stone_") || path.contains("granite") || path.contains("diorite")
                || path.contains("andesite") || path.contains("deepslate") || path.contains("sandstone")
                || path.equals("bricks") || path.startsWith("brick_");
        if (!stonePrefix) return false;
        return path.endsWith("_stairs") || path.endsWith("_slab") || path.endsWith("_wall")
                || path.endsWith("bricks") || path.equals("stone_bricks") || path.equals("chiseled_stone_bricks")
                || path.equals("polished_granite") || path.equals("polished_diorite") || path.equals("polished_andesite")
                || path.equals("sandstone") || path.equals("cut_sandstone");
    }

    private static Map<Item, List<CraftingRecipe>> getRecipeIndex(ServerLevel level) {
        RecipeManager rm = level.getRecipeManager();
        if (rm == CACHED_RECIPE_MANAGER && !RECIPES_BY_OUTPUT.isEmpty()) {
            return RECIPES_BY_OUTPUT;
        }
        Map<Item, List<CraftingRecipe>> idx = new HashMap<>();
        RegistryAccess access = level.registryAccess();
        for (CraftingRecipe recipe : rm.getAllRecipesFor(RecipeType.CRAFTING)) {
            if (recipe == null || recipe.isSpecial()) {
                continue;
            }
            ItemStack out = recipe.getResultItem(access);
            if (out.isEmpty() || out.getCount() <= 0 || recipe.getIngredients().isEmpty()) {
                continue;
            }
            idx.computeIfAbsent(out.getItem(), k -> new ArrayList<>()).add(recipe);
        }
        CACHED_RECIPE_MANAGER = rm;
        RECIPES_BY_OUTPUT = idx;
        return idx;
    }

    private static CraftPlan planCraft(
            Item target,
            int desiredCount,
            Map<Item, Integer> storageSnap,
            Map<Item, List<CraftingRecipe>> recipeIndex,
            RegistryAccess regAccess,
            boolean allowHutIntermediates,
            boolean reserveBuildTool
    ) {
        List<CraftingRecipe> recipes = recipeIndex.get(target);
        if (recipes == null || recipes.isEmpty()) {
            return null;
        }
        Map<Item, Integer> virtualStock = new HashMap<>(storageSnap);
        if (reserveBuildTool) {
            Item buildTool = ForgeRegistries.ITEMS.getValue(ResourceLocation.fromNamespaceAndPath("structurize", "sceptergold"));
            if (buildTool != null) {
                int btCount = virtualStock.getOrDefault(buildTool, 0);
                if (btCount > 0) {
                    int usable = Math.max(0, btCount - 1);
                    if (usable > 0) virtualStock.put(buildTool, usable);
                    else virtualStock.remove(buildTool);
                }
            }
        }
        Map<Item, Integer> rawUsed = new LinkedHashMap<>();
        Map<Item, Integer> surplus = new LinkedHashMap<>();
        int produced = 0;

        while (produced < desiredCount) {
            Map<Item, Integer> saveStock = new HashMap<>(virtualStock);
            Map<Item, Integer> saveRaw = new LinkedHashMap<>(rawUsed);
            Map<Item, Integer> saveSurplus = new LinkedHashMap<>(surplus);

            int batchOut = tryPlanOneBatch(target, virtualStock, rawUsed, surplus, recipeIndex, regAccess, 0, new HashSet<>(), allowHutIntermediates);
            if (batchOut <= 0) {
                virtualStock = saveStock;
                rawUsed = saveRaw;
                surplus = saveSurplus;
                break;
            }
            produced += batchOut;
        }

        if (produced <= 0 || rawUsed.isEmpty()) {
            return null;
        }
        return new CraftPlan(target, produced, rawUsed, surplus);
    }

    private static int tryPlanOneBatch(
            Item target,
            Map<Item, Integer> virtualStock,
            Map<Item, Integer> rawUsed,
            Map<Item, Integer> surplus,
            Map<Item, List<CraftingRecipe>> recipeIndex,
            RegistryAccess regAccess,
            int depth,
            Set<Item> visiting,
            boolean allowHutIntermediates
    ) {
        if (depth > MAX_CRAFT_DEPTH || !visiting.add(target)) {
            return 0;
        }
        try {
            List<CraftingRecipe> recipes = recipeIndex.get(target);
            if (recipes == null || recipes.isEmpty()) {
                return 0;
            }
            for (CraftingRecipe recipe : recipes) {
                ItemStack result = recipe.getResultItem(regAccess);
                if (result.isEmpty() || result.getCount() <= 0) continue;

                Map<Item, Integer> saveStock = new HashMap<>(virtualStock);
                Map<Item, Integer> saveRaw = new LinkedHashMap<>(rawUsed);
                Map<Item, Integer> saveSurplus = new LinkedHashMap<>(surplus);

                boolean ok = true;
                for (Ingredient ing : recipe.getIngredients()) {
                    if (ing == null || ing.isEmpty()) continue;
                    if (!satisfyIngredient(ing, virtualStock, rawUsed, surplus, recipeIndex, regAccess, depth, visiting, allowHutIntermediates)) {
                        ok = false;
                        break;
                    }
                }
                if (ok) {
                    return result.getCount();
                }

                virtualStock.clear();
                virtualStock.putAll(saveStock);
                rawUsed.clear();
                rawUsed.putAll(saveRaw);
                surplus.clear();
                surplus.putAll(saveSurplus);
            }
            return 0;
        } finally {
            visiting.remove(target);
        }
    }

    private static boolean satisfyIngredient(
            Ingredient ing,
            Map<Item, Integer> virtualStock,
            Map<Item, Integer> rawUsed,
            Map<Item, Integer> surplus,
            Map<Item, List<CraftingRecipe>> recipeIndex,
            RegistryAccess regAccess,
            int depth,
            Set<Item> visiting,
            boolean allowHutIntermediates
    ) {
        for (Map.Entry<Item, Integer> e : surplus.entrySet()) {
            if (e.getValue() > 0 && ing.test(new ItemStack(e.getKey(), 1))) {
                e.setValue(e.getValue() - 1);
                return true;
            }
        }
        for (Map.Entry<Item, Integer> e : virtualStock.entrySet()) {
            if (e.getValue() > 0) {
                Item item = e.getKey();
                ItemStack testStack = new ItemStack(item, 1);
                if (!item.hasCraftingRemainingItem(testStack) && ing.test(testStack)) {
                    e.setValue(e.getValue() - 1);
                    rawUsed.merge(item, 1, Integer::sum);
                    return true;
                }
            }
        }
        if (depth >= MAX_CRAFT_DEPTH) {
            return false;
        }
        for (ItemStack option : ing.getItems()) {
            if (option.isEmpty()) continue;
            Item optItem = option.getItem();
            if (!isAllowedIntermediate(optItem, allowHutIntermediates) || optItem.hasCraftingRemainingItem(option)) {
                continue;
            }
            int made = tryPlanOneBatch(optItem, virtualStock, rawUsed, surplus, recipeIndex, regAccess, depth + 1, visiting, allowHutIntermediates);
            if (made > 0) {
                if (made > 1) {
                    surplus.merge(optItem, made - 1, Integer::sum);
                }
                return true;
            }
        }
        return false;
    }

    private static boolean isAllowedIntermediate(Item item, boolean allowHutIntermediates) {
        if (item == Items.STICK || item == Items.PAPER || item == Items.BOOK) {
            return true;
        }
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(item);
        if (id == null) return false;
        if (allowHutIntermediates) {
            if ("structurize".equals(id.getNamespace()) && "sceptergold".equals(id.getPath())) {
                return true;
            }
            if (STARTER_TOOLS.contains(item)
                    || item == Items.CHEST || item == Items.BARREL || item == Items.COMPOSTER
                    || item == Items.CRAFTING_TABLE || item == Items.FURNACE || item == Items.LADDER
                    || item == Items.TORCH || item == Items.LEATHER_BOOTS) {
                return true;
            }
        }
        String p = id.getPath().toLowerCase(Locale.ROOT);
        return p.endsWith("_planks") || p.endsWith("_slab") || p.equals("stone_bricks")
                || p.equals("sandstone") || p.endsWith("_wool");
    }
}
