package com.mirage.colonygovernor.client;

import com.ldtteam.blockui.controls.Text;
import com.mirage.colonygovernor.network.StateResponsePacket;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cache client leger des bonus de coaching du Gouverneur par colonie et par citoyen,
 * utilise par JobWindowCitizenMixin pour afficher le bonus en direct sur la fiche metier native.
 */
public final class ClientCoachingCache {

    public record CitizenBonus(int citizenId, String citizenName, String skillsLabel, int statBonus, double xpPerCycle) {
    }

    private record ColonyCoaching(boolean enabled, Map<Integer, CitizenBonus> byId, Map<String, CitizenBonus> byName) {
    }

    private static final Map<String, ColonyCoaching> CACHE = new ConcurrentHashMap<>();

    private static String trackedKey = "";
    private static int trackedCitizenId = -1;
    private static String trackedCitizenName = "";
    private static WeakReference<Text> trackedBadge = new WeakReference<>(null);

    private ClientCoachingCache() {
    }

    private static String key(ResourceLocation dim, int colonyId) {
        return dim.toString() + "#" + colonyId;
    }

    public static void update(StateResponsePacket packet) {
        if (packet == null || !packet.found()) {
            return;
        }
        String k = key(packet.dimension(), packet.colonyId());
        Map<Integer, CitizenBonus> byId = new HashMap<>();
        Map<String, CitizenBonus> byName = new HashMap<>();
        for (StateResponsePacket.CoachedView cw : packet.coachedWorkers()) {
            CitizenBonus b = new CitizenBonus(cw.citizenId(), cw.citizenName(), cw.skillsLabel(), cw.statBonus(), cw.xpPerCycle());
            byId.put(cw.citizenId(), b);
            if (cw.citizenName() != null && !cw.citizenName().isBlank()) {
                byName.put(cw.citizenName().toLowerCase(Locale.ROOT), b);
            }
        }
        CACHE.put(k, new ColonyCoaching(packet.coachingEnabled(), Map.copyOf(byId), Map.copyOf(byName)));

        Text active = trackedBadge.get();
        if (active != null && k.equals(trackedKey)) {
            active.setText(badgeComponent(packet.dimension(), packet.colonyId(), trackedCitizenId, trackedCitizenName));
        }
    }

    public static void trackActiveBadge(ResourceLocation dim, int colonyId, int citizenId, String citizenName, Text badge) {
        trackedKey = key(dim, colonyId);
        trackedCitizenId = citizenId;
        trackedCitizenName = citizenName != null ? citizenName : "";
        trackedBadge = new WeakReference<>(badge);
    }

    public static Component badgeComponent(ResourceLocation dim, int colonyId, int citizenId, String citizenName) {
        ColonyCoaching data = CACHE.get(key(dim, colonyId));
        if (data == null || !data.enabled()) {
            return Component.translatable("com.colonygovernor.gui.job_badge_inactive");
        }
        CitizenBonus bonus = data.byId().get(citizenId);
        if (bonus == null && citizenName != null && !citizenName.isBlank()) {
            bonus = data.byName().get(citizenName.toLowerCase(Locale.ROOT));
        }
        if (bonus == null || bonus.statBonus() <= 0) {
            return Component.translatable("com.colonygovernor.gui.job_badge_inactive");
        }
        return Component.translatable(
                "com.colonygovernor.gui.job_badge_active",
                bonus.statBonus(),
                bonus.skillsLabel(),
                String.format(Locale.ROOT, "%.1f", bonus.xpPerCycle())
        );
    }

    public static void clear() {
        CACHE.clear();
        trackedKey = "";
        trackedCitizenId = -1;
        trackedCitizenName = "";
        trackedBadge = new WeakReference<>(null);
    }
}
