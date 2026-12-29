package com.mirage.colonygovernor.client;

import com.ldtteam.blockui.controls.ButtonImage;
import com.ldtteam.blockui.controls.Text;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.network.StateResponsePacket;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cache client des bonus de coaching ET des effets de potion octroyes par le Gouverneur (v1.5.1),
 * utilise par MainWindowCitizenMixin pour afficher les vraies icones de potion sans particules
 * quand le joueur fait clic droit sur un citoyen.
 */
public final class ClientCoachingCache {

    public static final ResourceLocation ICON_GOVERNOR_BOON =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/mob_effect/governor_boon.png");
    public static final ResourceLocation ICON_SPEED =
            ResourceLocation.fromNamespaceAndPath("minecraft", "textures/mob_effect/speed.png");
    public static final ResourceLocation ICON_HASTE =
            ResourceLocation.fromNamespaceAndPath("minecraft", "textures/mob_effect/haste.png");

    public record CitizenBonus(int citizenId, String citizenName, Component skillsDisplay, int statBonus, double xpPerCycle) {
    }

    public record CitizenPotionEffects(int speedAmp, int hasteAmp, boolean permanent, int durationSeconds, String reasonKey) {
    }

    private record ColonyCoaching(
            boolean enabled,
            Map<Integer, CitizenBonus> byId,
            Map<String, CitizenBonus> byName,
            Map<Integer, CitizenPotionEffects> boostsById
    ) {
    }

    private static final Map<String, ColonyCoaching> CACHE = new ConcurrentHashMap<>();

    private static String trackedKey = "";
    private static int trackedCitizenId = -1;
    private static String trackedCitizenName = "";
    private static WeakReference<Text> trackedBadge = new WeakReference<>(null);
    private static WeakReference<ButtonImage> trackedBoonIcon = new WeakReference<>(null);
    private static WeakReference<ButtonImage> trackedSpeedIcon = new WeakReference<>(null);
    private static WeakReference<ButtonImage> trackedHasteIcon = new WeakReference<>(null);
    private static boolean showBoostDetailInBadge = false;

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
            Component skills = cw.skillsDisplay() != null ? cw.skillsDisplay() : Component.literal(cw.skillsLabel());
            CitizenBonus b = new CitizenBonus(cw.citizenId(), cw.citizenName(), skills, cw.statBonus(), cw.xpPerCycle());
            byId.put(cw.citizenId(), b);
            if (cw.citizenName() != null && !cw.citizenName().isBlank()) {
                byName.put(cw.citizenName().toLowerCase(Locale.ROOT), b);
            }
        }
        Map<Integer, CitizenPotionEffects> boostsById = new HashMap<>();
        for (StateResponsePacket.BoostedCitizenView bc : packet.boostedCitizens()) {
            boostsById.put(bc.citizenId(), new CitizenPotionEffects(
                    bc.speedAmp(), bc.hasteAmp(), bc.permanent(), bc.durationSeconds(), bc.reasonKey()));
        }
        CACHE.put(k, new ColonyCoaching(packet.coachingEnabled(), Map.copyOf(byId), Map.copyOf(byName), Map.copyOf(boostsById)));

        if (k.equals(trackedKey)) {
            refreshTrackedUi(packet.dimension(), packet.colonyId());
        }
    }

    public static void trackActiveBadge(ResourceLocation dim, int colonyId, int citizenId, String citizenName, Text badge) {
        trackedKey = key(dim, colonyId);
        trackedCitizenId = citizenId;
        trackedCitizenName = citizenName != null ? citizenName : "";
        trackedBadge = new WeakReference<>(badge);
        showBoostDetailInBadge = false;
    }

    public static void trackPotionIcons(ButtonImage boonIcon, ButtonImage speedIcon, ButtonImage hasteIcon) {
        trackedBoonIcon = new WeakReference<>(boonIcon);
        trackedSpeedIcon = new WeakReference<>(speedIcon);
        trackedHasteIcon = new WeakReference<>(hasteIcon);
    }

    public static void toggleBoostDetail(ResourceLocation dim, int colonyId) {
        showBoostDetailInBadge = !showBoostDetailInBadge;
        refreshTrackedUi(dim, colonyId);
    }

    public static CitizenPotionEffects potionEffectsFor(ResourceLocation dim, int colonyId, int citizenId) {
        ColonyCoaching data = CACHE.get(key(dim, colonyId));
        if (data == null) {
            return null;
        }
        return data.boostsById().get(citizenId);
    }

    public static void applyIconsState(ResourceLocation dim, int colonyId, int citizenId,
                                       ButtonImage boonIcon, ButtonImage speedIcon, ButtonImage hasteIcon) {
        CitizenPotionEffects fx = potionEffectsFor(dim, colonyId, citizenId);
        if (boonIcon != null) {
            boonIcon.setVisible(fx != null);
            if (fx != null) {
                boonIcon.setImage(ICON_GOVERNOR_BOON, false);
                boonIcon.setText(Component.empty());
            }
        }
        if (speedIcon != null) {
            boolean hasSpeed = fx != null && fx.speedAmp() >= 0;
            speedIcon.setVisible(hasSpeed);
            if (hasSpeed) {
                speedIcon.setImage(ICON_SPEED, false);
                speedIcon.setText(Component.literal("§e" + romanLevel(fx.speedAmp() + 1)));
            }
        }
        if (hasteIcon != null) {
            boolean hasHaste = fx != null && fx.hasteAmp() >= 0;
            hasteIcon.setVisible(hasHaste);
            if (hasHaste) {
                hasteIcon.setImage(ICON_HASTE, false);
                hasteIcon.setText(Component.literal("§e" + romanLevel(fx.hasteAmp() + 1)));
            }
        }
    }

    private static void refreshTrackedUi(ResourceLocation dim, int colonyId) {
        Text active = trackedBadge.get();
        if (active != null) {
            CitizenPotionEffects fx = potionEffectsFor(dim, colonyId, trackedCitizenId);
            if (showBoostDetailInBadge && fx != null) {
                active.setText(potionDetailComponent(fx));
            } else {
                active.setText(badgeComponent(dim, colonyId, trackedCitizenId, trackedCitizenName));
            }
        }
        applyIconsState(dim, colonyId, trackedCitizenId,
                trackedBoonIcon.get(), trackedSpeedIcon.get(), trackedHasteIcon.get());
    }

    public static Component potionDetailComponent(CitizenPotionEffects fx) {
        if (fx == null) {
            return Component.empty();
        }
        StringBuilder effects = new StringBuilder();
        if (fx.speedAmp() >= 0) {
            effects.append(Component.translatable("com.colonygovernor.potion.speed", romanLevel(fx.speedAmp() + 1)).getString());
        }
        if (fx.hasteAmp() >= 0) {
            if (effects.length() > 0) effects.append(" + ");
            effects.append(Component.translatable("com.colonygovernor.potion.haste", romanLevel(fx.hasteAmp() + 1)).getString());
        }
        if (fx.permanent()) {
            return Component.translatable("com.colonygovernor.gui.citizen_potion_perm", effects.toString());
        }
        return Component.translatable("com.colonygovernor.gui.citizen_potion_timed", effects.toString(), fx.durationSeconds());
    }

    public static Component badgeComponent(ResourceLocation dim, int colonyId, int citizenId, String citizenName) {
        ColonyCoaching data = CACHE.get(key(dim, colonyId));
        if (data == null || !data.enabled()) {
            CitizenPotionEffects fx = data != null ? data.boostsById().get(citizenId) : null;
            if (fx != null) {
                return potionDetailComponent(fx);
            }
            return Component.translatable("com.colonygovernor.gui.job_badge_inactive");
        }
        CitizenBonus bonus = data.byId().get(citizenId);
        if (bonus == null && citizenName != null && !citizenName.isBlank()) {
            bonus = data.byName().get(citizenName.toLowerCase(Locale.ROOT));
        }
        if (bonus == null || bonus.statBonus() <= 0) {
            CitizenPotionEffects fx = data.boostsById().get(citizenId);
            if (fx != null) {
                return potionDetailComponent(fx);
            }
            return Component.translatable("com.colonygovernor.gui.job_badge_inactive");
        }
        return Component.translatable(
                "com.colonygovernor.gui.job_badge_active",
                bonus.statBonus(),
                bonus.skillsDisplay(),
                String.format(Locale.ROOT, "%.1f", bonus.xpPerCycle())
        );
    }

    public static String romanLevel(int tier) {
        return switch (tier) {
            case 2 -> "II";
            case 3 -> "III";
            default -> "I";
        };
    }

    public static void clear() {
        CACHE.clear();
        trackedKey = "";
        trackedCitizenId = -1;
        trackedCitizenName = "";
        trackedBadge = new WeakReference<>(null);
        trackedBoonIcon = new WeakReference<>(null);
        trackedSpeedIcon = new WeakReference<>(null);
        trackedHasteIcon = new WeakReference<>(null);
        showBoostDetailInBadge = false;
    }
}
