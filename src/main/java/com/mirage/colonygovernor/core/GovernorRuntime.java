package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;

import java.util.HashMap;
import java.util.Map;

/** Registre des ColonyRuntime, un par colonie (dimension + id). Vide a l'arret du serveur. */
public final class GovernorRuntime {
    private static final Map<String, ColonyRuntime> COLONIES = new HashMap<>();

    private GovernorRuntime() {
    }

    public static ColonyRuntime of(IColony colony) {
        return COLONIES.computeIfAbsent(ColonyFacade.keyOf(colony), key -> new ColonyRuntime());
    }

    public static void clear() {
        COLONIES.clear();
    }
}
