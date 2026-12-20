package com.mirage.colonygovernor.core;

/** Instantane lisible de la colonie, calcule a chaque cycle et donne aux politiques. */
public record ColonyState(
        int colonyId,
        String colonyName,
        int citizens,
        int maxCitizens,
        int unemployed,
        int vacantSlots,
        double happiness,
        boolean underAttack,
        long gameTime
) {
}
