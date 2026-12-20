package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;

import java.util.List;

/**
 * Une politique observe l'etat de la colonie et renvoie les actions qu'elle recommande.
 * Elle ne MODIFIE RIEN dans evaluate() : toute modification passe par GovernorAction.executor.
 */
public interface GovernorPolicy {
    String id();

    List<GovernorAction> evaluate(IColony colony, ColonyState state);
}
