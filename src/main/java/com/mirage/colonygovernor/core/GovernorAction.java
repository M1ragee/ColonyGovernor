package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import net.minecraft.network.chat.Component;

/**
 * Une decision du Gouverneur. En mode AUTO elle est executee tout de suite, en mode ADVISE elle devient
 * une proposition que le joueur approuve ou refuse.
 *
 * @param policyId     identifiant de la politique qui l'a produite
 * @param dedupKey     cle qui identifie "le meme probleme" (evite de reproposer en boucle)
 * @param description  resume une ligne (chat, commandes, journal)
 * @param detailTitle  ligne 1 de la carte UI (objet / batiment / position)
 * @param detailTarget ligne 2 de la carte UI (cible / citoyen propose)
 * @param detailReason ligne 3 de la carte UI (pourquoi cette decision)
 * @param priority     plus grand = plus urgent
 * @param executor     effectue l'action ; renvoie le nombre de changements appliques
 */
public record GovernorAction(
        String policyId,
        String dedupKey,
        Component description,
        Component detailTitle,
        Component detailTarget,
        Component detailReason,
        int priority,
        Executor executor
) {
    /** Constructeur compact retrocompatible pour les actions sans lignes de detail separees. */
    public GovernorAction(String policyId, String dedupKey, Component description, int priority, Executor executor) {
        this(policyId, dedupKey, description, description, Component.empty(), Component.empty(), priority, executor);
    }

    @FunctionalInterface
    public interface Executor {
        int execute(IColony colony);
    }
}
