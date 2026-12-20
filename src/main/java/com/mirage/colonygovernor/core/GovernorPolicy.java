package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;

import java.util.List;

/**
 * Une politique observe l'etat de la colonie et renvoie des actions envisageables.
 * Elle ne modifie jamais la colonie dans evaluate() : seule l'action (executor) ecrit.
 */
public interface GovernorPolicy {
    String id();

    /**
     * Si vrai, les actions produites par cette politique sont toujours proposees au joueur
     * (jamais executees automatiquement sans validation, meme en mode AUTO).
     */
    default boolean adviseOnly() {
        return false;
    }

    List<GovernorAction> evaluate(IColony colony, ColonyState state);
}
