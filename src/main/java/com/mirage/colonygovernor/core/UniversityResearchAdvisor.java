package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.research.IGlobalResearch;
import com.minecolonies.api.research.IGlobalResearchTree;
import com.minecolonies.api.research.ILocalResearchTree;
import com.minecolonies.api.research.IResearchCost;
import com.minecolonies.api.research.IResearchManager;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingUniversity;
import com.mirage.colonygovernor.core.GovernorDoctrine.Preset;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Suivi actif de l'Universite (v1.4) :
 * - Detecte quand l'Universite est construite (L1+) mais qu'aucune recherche n'est en cours.
 * - Parcourt l'arbre reel de MineColonies (IGlobalResearchTree) et filtre les recherches reellement
 *   demarrables (canResearch + isResearchRequirementsFulfilled).
 * - Selectionne la recherche la plus coherente avec la Doctrine active (Capitaine -> Combat,
 *   Maire -> Civil/Sante, Intendant -> Technologie/Logistique, Erudit -> Deblocages rapides).
 * - Notifie le joueur et cree les requisitions d'objets necessaires pour la lancer.
 */
public final class UniversityResearchAdvisor {

    private static final Map<String, ResourceLocation> LAST_RECOMMENDED = new ConcurrentHashMap<>();

    private UniversityResearchAdvisor() {
    }

    public static boolean hasActiveResearch(IColony colony) {
        if (colony == null) {
            return false;
        }
        IResearchManager rm = colony.getResearchManager();
        if (rm == null || rm.getResearchTree() == null) {
            return false;
        }
        return !rm.getResearchTree().getResearchInProgress().isEmpty();
    }

    public static void inspect(IColony colony) {
        if (colony == null || RaidCrisisManager.isUnderRaid(colony)) {
            return;
        }
        BuildingUniversity uni = findBuiltUniversity(colony);
        if (uni == null) {
            return;
        }
        IResearchManager rm = colony.getResearchManager();
        if (rm == null || rm.getResearchTree() == null) {
            return;
        }
        ILocalResearchTree localTree = rm.getResearchTree();
        if (!localTree.getResearchInProgress().isEmpty()) {
            LAST_RECOMMENDED.remove(ColonyFacade.keyOf(colony));
            return;
        }

        IGlobalResearchTree globalTree = IGlobalResearchTree.getInstance();
        if (globalTree == null) {
            return;
        }

        IGlobalResearch best = pickBestAvailableResearch(colony, uni, localTree, globalTree);
        if (best == null) {
            return;
        }

        String colKey = ColonyFacade.keyOf(colony);
        LAST_RECOMMENDED.put(colKey, best.getId());
        Component resName = researchDisplayName(best);

        NotificationInbox.push(colony, "uni_idle:" + best.getId(), Component.translatable(
                "com.colonygovernor.alert.university_idle", colony.getName(), resName
        ));

        int created = 0;
        for (IResearchCost cost : best.getCostList()) {
            if (created >= 2) {
                break;
            }
            if (cost == null || cost.getCount() <= 0) {
                continue;
            }
            List<Item> items = cost.getItems();
            if (items == null || items.isEmpty()) {
                continue;
            }
            Item item = items.get(0);
            if (item == null) {
                continue;
            }
            ResourceLocation itemId = ForgeRegistries.ITEMS.getKey(item);
            if (itemId == null) {
                continue;
            }
            String dedupKey = "research:" + best.getId().getPath() + ":" + itemId.getPath();
            GovernorQuestManager.ensureRequisition(
                    colony,
                    dedupKey,
                    item,
                    cost.getCount(),
                    Component.translatable("com.colonygovernor.quest.reason.university_research", resName)
            );
            created++;
        }
    }

    private static BuildingUniversity findBuiltUniversity(IColony colony) {
        BuildingUniversity best = null;
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b instanceof BuildingUniversity uni && ColonyFacade.isBuiltAndActive(uni)) {
                if (best == null || uni.getBuildingLevel() > best.getBuildingLevel()) {
                    best = uni;
                }
            }
        }
        return best;
    }

    private static IGlobalResearch pickBestAvailableResearch(
            IColony colony,
            BuildingUniversity uni,
            ILocalResearchTree localTree,
            IGlobalResearchTree globalTree
    ) {
        Preset preset = GovernorDoctrine.getPreset(colony);
        Set<ResourceLocation> visited = new HashSet<>();
        Queue<IGlobalResearch> queue = new ArrayDeque<>();

        for (ResourceLocation branch : globalTree.getBranches()) {
            List<ResourceLocation> primaries = globalTree.getPrimaryResearch(branch);
            if (primaries == null) continue;
            for (ResourceLocation id : primaries) {
                IGlobalResearch r = globalTree.getResearch(branch, id);
                if (r != null && visited.add(r.getId())) {
                    queue.add(r);
                }
            }
        }

        IGlobalResearch best = null;
        int bestScore = Integer.MIN_VALUE;

        while (!queue.isEmpty()) {
            IGlobalResearch cur = queue.poll();
            List<ResourceLocation> children = cur.getChildren();
            if (children != null) {
                for (ResourceLocation childId : children) {
                    IGlobalResearch child = globalTree.getResearch(cur.getBranch(), childId);
                    if (child != null && visited.add(child.getId())) {
                        queue.add(child);
                    }
                }
            }

            if (cur.isHidden() || cur.isAutostart() || localTree.isComplete(cur.getId())) {
                continue;
            }
            if (!cur.canResearch(uni, localTree)) {
                continue;
            }
            if (!globalTree.isResearchRequirementsFulfilled(cur.getResearchRequirements(), colony)) {
                continue;
            }

            int score = scoreResearch(colony, cur, preset);
            if (score > bestScore) {
                bestScore = score;
                best = cur;
            }
        }
        return best;
    }

    private static int scoreResearch(IColony colony, IGlobalResearch res, Preset preset) {
        int score = 100 - (res.getDepth() * 14);
        String branch = res.getBranch() != null ? res.getBranch().getPath().toLowerCase(Locale.ROOT) : "";
        String id = res.getId() != null ? res.getId().getPath().toLowerCase(Locale.ROOT) : "";

        switch (preset) {
            case CAPTAIN -> {
                if (branch.contains("combat") || id.contains("guard") || id.contains("barracks")
                        || id.contains("archery") || id.contains("armor") || id.contains("shield")
                        || id.contains("tactic") || id.contains("melee")) {
                    score += 36;
                }
            }
            case MAYOR -> {
                if (branch.contains("civilian") || id.contains("hospital") || id.contains("healer")
                        || id.contains("citizen") || id.contains("stamina") || id.contains("food")
                        || id.contains("school") || id.contains("happy") || id.contains("house")) {
                    score += 36;
                }
            }
            case STEWARD -> {
                if (branch.contains("technology") || id.contains("warehouse") || id.contains("courier")
                        || id.contains("delivery") || id.contains("mine") || id.contains("wood")
                        || id.contains("stone") || id.contains("smith") || id.contains("sift")) {
                    score += 36;
                }
            }
            case SCHOLAR -> {
                if (branch.contains("technology") || id.contains("library") || id.contains("school")
                        || id.contains("university") || id.contains("knowledge") || id.contains("academic")) {
                    score += 32;
                }
                score += Math.max(0, 12 - res.getDepth() * 2);
            }
            default -> {
                if (branch.contains("civilian") || branch.contains("technology")) {
                    score += 12;
                }
            }
        }

        for (IResearchCost cost : res.getCostList()) {
            if (cost != null && cost.getItems() != null && !cost.getItems().isEmpty()) {
                Item item = cost.getItems().get(0);
                if (item != null && GovernorTools.countItem(colony, item) >= cost.getCount()) {
                    score += 15;
                }
            }
        }
        return score;
    }

    private static Component researchDisplayName(IGlobalResearch res) {
        if (res.getName() != null) {
            return MutableComponent.create(res.getName());
        }
        return Component.literal(res.getId().getPath());
    }

    public static void resetAll() {
        LAST_RECOMMENDED.clear();
    }
}
