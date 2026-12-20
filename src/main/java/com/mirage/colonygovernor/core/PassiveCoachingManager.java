package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coaching passif permanent des competences des ouvriers par le Gouverneur :
 * - Automatique a chaque cycle (aucun clic manuel, aucun spam chat).
 * - Cible les competences utiles de chaque profession et accorde un gain d'XP continu
 *   proportionnel a l'Intelligence et au Knowledge du Gouverneur.
 */
public final class PassiveCoachingManager {

    public record CoachedWorker(
            String citizenName,
            String buildingName,
            String skillsLabel,
            String bonusLabel
    ) {
    }

    private static final Map<String, Boolean> ENABLED = new ConcurrentHashMap<>();
    private static final Map<String, List<CoachedWorker>> LAST_COACHED = new ConcurrentHashMap<>();

    private PassiveCoachingManager() {
    }

    public static boolean isEnabled(IColony colony) {
        return ENABLED.getOrDefault(ColonyFacade.keyOf(colony), true);
    }

    public static boolean toggle(IColony colony) {
        String key = ColonyFacade.keyOf(colony);
        boolean next = !ENABLED.getOrDefault(key, true);
        ENABLED.put(key, next);
        if (!next) {
            LAST_COACHED.put(key, List.of());
        }
        return next;
    }

    public static List<CoachedWorker> activeCoached(IColony colony) {
        return LAST_COACHED.getOrDefault(ColonyFacade.keyOf(colony), List.of());
    }

    public static void applyPassiveCoaching(IColony colony, GovernorProfile profile) {
        String key = ColonyFacade.keyOf(colony);
        if (!isEnabled(colony)) {
            LAST_COACHED.put(key, List.of());
            return;
        }

        double xpPerCycle = 1.0 + (profile.intelligence() * 0.15) + (profile.knowledge() * 0.10);
        String bonusLabel = String.format(Locale.ROOT, "+%.1f XP/c", xpPerCycle);

        List<CoachedWorker> coached = new ArrayList<>();
        for (IBuilding building : colony.getServerBuildingManager().getBuildings().values()) {
            if (building == null || !building.isBuilt() || building.getAllAssignedCitizen().isEmpty()) {
                continue;
            }
            String schematic = building.getSchematicName();
            String skills = skillsForBuilding(schematic);
            String bName = ColonyFacade.buildingDisplayName(building).getString();

            for (ICitizenData citizen : building.getAllAssignedCitizen()) {
                if (citizen == null) {
                    continue;
                }
                citizen.getEntity().ifPresent(entity -> {
                    var expHandler = entity.getCitizenExperienceHandler();
                    if (expHandler != null) {
                        expHandler.addExperience(xpPerCycle);
                    }
                });
                coached.add(new CoachedWorker(
                        citizen.getName() != null ? citizen.getName() : "?",
                        bName,
                        skills,
                        bonusLabel
                ));
            }
        }
        LAST_COACHED.put(key, List.copyOf(coached));
    }

    private static String skillsForBuilding(String schematic) {
        String s = schematic != null ? schematic.toLowerCase(Locale.ROOT) : "";
        if (s.contains("miner")) return "Strength / Stamina";
        if (s.contains("lumberjack") || s.contains("forester")) return "Strength / Focus";
        if (s.contains("builder")) return "Adaptability / Athletics";
        if (s.contains("farmer") || s.contains("herder") || s.contains("fisher")) return "Stamina / Athletics";
        if (s.contains("delivery") || s.contains("courier") || s.contains("warehouse")) return "Agility / Adaptability";
        if (s.contains("guard") || s.contains("barracks") || s.contains("archery")) return "Stamina / Athletics";
        if (s.contains("cook") || s.contains("baker") || s.contains("restaurant")) return "Knowledge / Adaptability";
        if (s.contains("hospital") || s.contains("library") || s.contains("university")) return "Intelligence / Knowledge";
        return "Intelligence / Adaptability";
    }

    public static void resetAll() {
        ENABLED.clear();
        LAST_COACHED.clear();
    }
}
