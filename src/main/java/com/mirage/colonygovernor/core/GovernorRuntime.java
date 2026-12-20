package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Registre des ColonyRuntime, un par colonie (dimension + id). Vide a l'arret du serveur. */
public final class GovernorRuntime {
    private static final int PRUNE_INTERVAL = 100;
    private static final Map<String, ColonyRuntime> COLONIES = new HashMap<>();
    private static int accessCounter = 0;

    private GovernorRuntime() {
    }

    public static ColonyRuntime of(IColony colony) {
        if (++accessCounter >= PRUNE_INTERVAL) {
            accessCounter = 0;
            pruneStale(ColonyFacade.activeColonyKeys());
        }
        return COLONIES.computeIfAbsent(ColonyFacade.keyOf(colony), key -> new ColonyRuntime());
    }

    public static void pruneStale(Set<String> activeKeys) {
        COLONIES.keySet().retainAll(activeKeys);
    }

    public static void clear() {
        COLONIES.clear();
        accessCounter = 0;
    }
}
