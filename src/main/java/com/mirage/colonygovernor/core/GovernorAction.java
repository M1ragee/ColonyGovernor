package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import net.minecraft.network.chat.Component;

/**
 * Une decision du Gouverneur. En mode AUTO elle est executee tout de suite, en mode ADVISE elle devient
 * une proposition que le joueur approuve ou refuse.
 *
 * @param policyId    identifiant de la politique qui l'a produite
 * @param dedupKey    cle qui identifie "le meme probleme" (evite de reproposer en boucle)
 * @param description texte montre au joueur et ecrit dans le journal
 * @param priority    plus grand = plus urgent
 * @param executor    effectue l'action ; renvoie le nombre de changements appliques
 */
public record GovernorAction(String policyId, String dedupKey, Component description, int priority, Executor executor) {

    @FunctionalInterface
    public interface Executor {
        int execute(IColony colony);
    }
}
