package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.entity.citizen.citizenhandlers.ICitizenSkillHandler;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.GovernorManager;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Profil derive des competences du Gouverneur assigne (Intelligence, Knowledge).
 * Utilise une lecture defensive pour rester resilient face aux variations mineures de l'API MineColonies.
 */
public record GovernorProfile(
        int intelligence,
        int knowledge,
        int cycleIntervalSeconds,
        int actionBudget,
        double minStockCoverage,
        int boostDurationSeconds,
        boolean smartHousingMatching
) {
    private static final int DEFAULT_CYCLE_INTERVAL_SECONDS = 15;

    public static GovernorProfile defaultProfile() {
        int baseBudget = GovernorConfig.SERVER.maxActionsPerCycle.get();
        return new GovernorProfile(1, 1, DEFAULT_CYCLE_INTERVAL_SECONDS, baseBudget, 0.50, 20, false);
    }

    public static GovernorProfile fromColony(IColony colony) {
        int baseBudget = GovernorConfig.SERVER.maxActionsPerCycle.get();

        Optional<ICitizenData> govOpt = GovernorManager.getAssignedGovernor(colony);
        if (govOpt.isEmpty()) {
            return new GovernorProfile(1, 1, DEFAULT_CYCLE_INTERVAL_SECONDS, baseBudget, 0.50, 20, false);
        }

        ICitizenData gov = govOpt.get();
        int intel = extractSkillLevel(gov.getCitizenSkillHandler(), "INTELLIGENCE");
        int know = extractSkillLevel(gov.getCitizenSkillHandler(), "KNOWLEDGE");

        double speedFactor = Math.max(0.50, 1.0 - (intel / 120.0));
        int interval = Math.max(5, (int) Math.round(DEFAULT_CYCLE_INTERVAL_SECONDS * speedFactor));

        int bonusActions = Math.min(baseBudget, intel / 15);
        int budget = Math.max(1, baseBudget + bonusActions);

        double minCoverage = Math.max(0.25, 0.60 - (know * 0.005));
        int boostSeconds = Math.min(60, 15 + intel / 2);
        boolean smartHousing = know >= 5 || intel >= 10;
        return new GovernorProfile(intel, know, interval, budget, minCoverage, boostSeconds, smartHousing);
    }

    private static int extractSkillLevel(ICitizenSkillHandler handler, String skillUpper) {
        if (handler == null) {
            return 1;
        }
        try {
            Method getSkills = handler.getClass().getMethod("getSkills");
            Object skillsObj = getSkills.invoke(handler);
            if (skillsObj instanceof Map<?, ?> map) {
                int best = 1;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    String keyName = String.valueOf(entry.getKey()).toUpperCase(Locale.ROOT);
                    if (keyName.contains(skillUpper)) {
                        int lvl = readLevel(entry.getValue());
                        if (lvl > best) {
                            best = lvl;
                        }
                    }
                }
                return best;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return 1;
    }

    private static int readLevel(Object skillEntry) {
        if (skillEntry == null) {
            return 1;
        }
        if (skillEntry instanceof Number n) {
            return Math.max(1, n.intValue());
        }
        for (String methodName : new String[]{"getLevel", "level", "getAdeptness"}) {
            try {
                Method m = skillEntry.getClass().getMethod(methodName);
                Object val = m.invoke(skillEntry);
                if (val instanceof Number n) {
                    return Math.max(1, n.intValue());
                }
            } catch (ReflectiveOperationException ignored) {
            }
        }
        return 1;
    }
}
