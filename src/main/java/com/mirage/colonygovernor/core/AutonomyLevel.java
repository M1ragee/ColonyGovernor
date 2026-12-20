package com.mirage.colonygovernor.core;

import java.util.Locale;

/** Niveau d'autonomie du Gouverneur, reglable par colonie. */
public enum AutonomyLevel {
    /** Ne fait rien. */
    OFF,
    /** Analyse la colonie et PROPOSE des actions que le joueur valide ou refuse. */
    ADVISE,
    /** Analyse et execute les actions seul. */
    AUTO;

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public String translationKey() {
        return "com.colonygovernor.mode." + id();
    }

    public static AutonomyLevel fromId(String id, AutonomyLevel fallback) {
        for (AutonomyLevel level : values()) {
            if (level.id().equalsIgnoreCase(id)) {
                return level;
            }
        }
        return fallback;
    }
}
