package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.GovernorSavedData;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Personnalites / Doctrines du Gouverneur (v1.1) :
 * - 5 presets immersifs (Batisseur, Intendant, Capitaine, Erudit, Maire) + mode Personnalise (5 piliers 1..5).
 * - Ne modifie JAMAIS le socle vital de depart (Batisseur N1 -> Bucheron -> Mine).
 * - Oriente les priorites d'expansion, la cible de gardes et les choix d'urbanisme.
 */
public final class GovernorDoctrine {

    public enum Pillar {
        RESOURCES(0, "com.colonygovernor.pillar.resources"),
        LOGISTICS(1, "com.colonygovernor.pillar.logistics"),
        POPULATION(2, "com.colonygovernor.pillar.population"),
        DEFENSE(3, "com.colonygovernor.pillar.defense"),
        RESEARCH(4, "com.colonygovernor.pillar.research");

        private final int index;
        private final String translationKey;

        Pillar(int index, String translationKey) {
            this.index = index;
            this.translationKey = translationKey;
        }

        public int index() {
            return index;
        }

        public String translationKey() {
            return translationKey;
        }
    }

    public enum Preset {
        BUILDER("builder", "com.colonygovernor.doctrine.builder", "com.colonygovernor.doctrine.builder.desc",
                new int[]{4, 4, 4, 3, 3}, 1.00),
        STEWARD("steward", "com.colonygovernor.doctrine.steward", "com.colonygovernor.doctrine.steward.desc",
                new int[]{5, 5, 3, 2, 4}, 0.95),
        CAPTAIN("captain", "com.colonygovernor.doctrine.captain", "com.colonygovernor.doctrine.captain.desc",
                new int[]{3, 3, 3, 5, 3}, 1.35),
        SCHOLAR("scholar", "com.colonygovernor.doctrine.scholar", "com.colonygovernor.doctrine.scholar.desc",
                new int[]{3, 4, 3, 2, 5}, 0.85),
        MAYOR("mayor", "com.colonygovernor.doctrine.mayor", "com.colonygovernor.doctrine.mayor.desc",
                new int[]{3, 3, 5, 3, 3}, 1.00),
        CUSTOM("custom", "com.colonygovernor.doctrine.custom", "com.colonygovernor.doctrine.custom.desc",
                new int[]{4, 4, 4, 3, 3}, 1.00);

        private final String id;
        private final String titleKey;
        private final String descKey;
        private final int[] defaultWeights;
        private final double guardRatioMult;

        Preset(String id, String titleKey, String descKey, int[] defaultWeights, double guardRatioMult) {
            this.id = id;
            this.titleKey = titleKey;
            this.descKey = descKey;
            this.defaultWeights = defaultWeights;
            this.guardRatioMult = guardRatioMult;
        }

        public String id() {
            return id;
        }

        public String titleKey() {
            return titleKey;
        }

        public String descKey() {
            return descKey;
        }

        public int defaultWeight(Pillar pillar) {
            return defaultWeights[pillar.index()];
        }

        public double guardRatioMult() {
            return guardRatioMult;
        }

        public Preset next() {
            Preset[] all = values();
            return all[(ordinal() + 1) % all.length];
        }

        public static Preset fromId(String raw) {
            if (raw == null || raw.isBlank()) {
                return BUILDER;
            }
            String lower = raw.toLowerCase(Locale.ROOT);
            for (Preset p : values()) {
                if (p.id.equals(lower)) {
                    return p;
                }
            }
            return BUILDER;
        }
    }

    private static final Map<String, Preset> DOCTRINES = new ConcurrentHashMap<>();
    private static final Map<String, int[]> CUSTOM_WEIGHTS = new ConcurrentHashMap<>();

    private GovernorDoctrine() {
    }

    public static Preset getPreset(IColony colony) {
        if (colony == null) {
            return Preset.BUILDER;
        }
        return DOCTRINES.getOrDefault(ColonyFacade.keyOf(colony), Preset.BUILDER);
    }

    public static void setPresetInternal(IColony colony, Preset preset) {
        if (colony != null && preset != null) {
            DOCTRINES.put(ColonyFacade.keyOf(colony), preset);
        }
    }

    public static Preset setPreset(IColony colony, Preset preset) {
        Preset safe = preset != null ? preset : Preset.BUILDER;
        DOCTRINES.put(ColonyFacade.keyOf(colony), safe);
        GovernorSavedData.saveColonySettings(colony);
        return safe;
    }

    public static Preset cyclePreset(IColony colony) {
        return setPreset(colony, getPreset(colony).next());
    }

    public static int[] getCustomWeights(IColony colony) {
        int[] raw = CUSTOM_WEIGHTS.get(ColonyFacade.keyOf(colony));
        if (raw == null || raw.length != 5) {
            return new int[]{4, 4, 4, 3, 3};
        }
        return Arrays.copyOf(raw, 5);
    }

    public static void setCustomWeightsInternal(IColony colony, int[] weights) {
        if (colony == null || weights == null || weights.length != 5) {
            return;
        }
        int[] clean = new int[5];
        for (int i = 0; i < 5; i++) {
            clean[i] = Math.max(1, Math.min(5, weights[i]));
        }
        CUSTOM_WEIGHTS.put(ColonyFacade.keyOf(colony), clean);
    }

    public static int cycleCustomWeight(IColony colony, int pillarIndex) {
        if (pillarIndex < 0 || pillarIndex >= 5) {
            return 3;
        }
        int[] weights = getCustomWeights(colony);
        int next = (weights[pillarIndex] % 5) + 1;
        weights[pillarIndex] = next;
        CUSTOM_WEIGHTS.put(ColonyFacade.keyOf(colony), weights);
        DOCTRINES.put(ColonyFacade.keyOf(colony), Preset.CUSTOM);
        GovernorSavedData.saveColonySettings(colony);
        return next;
    }

    /** Poids effectif (1..5) d'un pilier pour la colonie (preset actif ou custom). */
    public static int weight(IColony colony, Pillar pillar) {
        Preset preset = getPreset(colony);
        if (preset == Preset.CUSTOM) {
            return getCustomWeights(colony)[pillar.index()];
        }
        return preset.defaultWeight(pillar);
    }

    /** Delta de priorite (-6 .. +6) applique aux besoins non-vitaux selon la doctrine. */
    public static int priorityBonus(IColony colony, Pillar pillar) {
        int w = weight(colony, pillar);
        return (w - 3) * 3;
    }

    /** Multiplicateur de gardes recommandes (0.85 .. 1.35). */
    public static double guardMultiplier(IColony colony) {
        Preset preset = getPreset(colony);
        if (preset == Preset.CUSTOM) {
            int defW = getCustomWeights(colony)[Pillar.DEFENSE.index()];
            return 0.75 + (defW * 0.12);
        }
        return preset.guardRatioMult();
    }

    public static void resetAll() {
        DOCTRINES.clear();
        CUSTOM_WEIGHTS.clear();
    }
}
