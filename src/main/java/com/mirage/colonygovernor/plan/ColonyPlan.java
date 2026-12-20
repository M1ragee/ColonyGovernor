package com.mirage.colonygovernor.plan;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Modele immuable d'un plan de colonie charge depuis un datapack JSON. */
public record ColonyPlan(
        Map<String, Integer> workforcePriorities,
        List<Stage> stages
) {
    public static final int DEFAULT_WORKFORCE_PRIORITY = 50;

    public record Stage(String id, String name, List<Goal> goals) {
    }

    public record Goal(String building, String label, int minLevel, boolean requireStaffed) {
    }

    /**
     * Verifie si un batiment correspond a une cle d'objectif (supporte les alias separes par '|',
     * ex. "forester|lumberjack", et verifie schematicName ainsi que buildingDisplayName).
     */
    public static boolean matchesBuilding(String goalKey, String schematicName, String displayName) {
        if (goalKey == null || goalKey.isBlank()) {
            return false;
        }
        String lowerSchematic = schematicName != null ? schematicName.toLowerCase(Locale.ROOT) : "";
        String lowerDisplay = displayName != null ? displayName.toLowerCase(Locale.ROOT) : "";
        for (String token : goalKey.toLowerCase(Locale.ROOT).split("\\|")) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if ((!lowerSchematic.isEmpty() && lowerSchematic.contains(trimmed))
                    || (!lowerDisplay.isEmpty() && lowerDisplay.contains(trimmed))) {
                return true;
            }
        }
        return false;
    }

    /** Retourne la priorite de base pour un nom de schema de batiment. */
    public int priorityForBuilding(String schematicName) {
        if (schematicName == null || schematicName.isBlank()) {
            return DEFAULT_WORKFORCE_PRIORITY;
        }
        String lower = schematicName.toLowerCase(Locale.ROOT);
        int best = DEFAULT_WORKFORCE_PRIORITY;
        for (Map.Entry<String, Integer> entry : workforcePriorities.entrySet()) {
            String key = entry.getKey().toLowerCase(Locale.ROOT);
            if (!key.isBlank() && lower.contains(key)) {
                best = Math.max(best, entry.getValue());
            }
        }
        return best;
    }

    /** Plan par defaut integre (repli si aucun JSON de datapack n'est charge). */
    public static ColonyPlan builtInDefault() {
        Map<String, Integer> priorities = new LinkedHashMap<>();
        priorities.put("builder", 100);
        priorities.put("forester", 80);
        priorities.put("lumberjack", 80);
        priorities.put("miner", 75);
        priorities.put("warehouse", 70);
        priorities.put("deliveryman", 68);
        priorities.put("courier", 68);
        priorities.put("cook", 62);
        priorities.put("restaurant", 62);
        priorities.put("farmer", 60);
        priorities.put("baker", 58);
        priorities.put("guardtower", 55);
        priorities.put("barracks", 55);
        priorities.put("hospital", 54);

        List<Stage> stages = List.of(
                new Stage("foundations", "Foundations", List.of(
                        new Goal("townhall", "Town Hall", 1, false),
                        new Goal("builder", "Builder's Hut", 1, true)
                )),
                new Stage("resources", "Basic Resources", List.of(
                        new Goal("forester|lumberjack", "Forester's Hut", 1, true),
                        new Goal("miner", "Miner's Hut", 1, true)
                )),
                new Stage("logistics", "Logistics", List.of(
                        new Goal("warehouse", "Warehouse", 1, false),
                        new Goal("deliveryman|courier", "Courier's Hut", 1, true)
                )),
                new Stage("food", "Food & Sustenance", List.of(
                        new Goal("cook|restaurant", "Restaurant", 1, true),
                        new Goal("farmer|farm", "Farm", 1, true)
                )),
                new Stage("growth", "Security & Growth", List.of(
                        new Goal("guardtower|guard", "Guard Tower", 1, true),
                        new Goal("townhall", "Town Hall", 2, false)
                ))
        );

        return new ColonyPlan(Map.copyOf(priorities), stages);
    }
}
