package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.entity.citizen.Skill;
import com.minecolonies.api.entity.citizen.citizenhandlers.ICitizenSkillHandler;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.GovernorManager;
import com.mirage.colonygovernor.GovernorSavedData;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coaching passif permanent (v1.0.2-fix) :
 * - Parcourt directement les citoyens ayant un vrai poste (citizen.getWorkBuilding() != null && citizen.getJob() != null) :
 *   detecte le Batisseur des le niveau 0 (en train de construire sa propre cabane) et evite que les maisons/tavernes
 *   n'ecrasent ou ne dupliquent les bonus metier.
 * - Accorde un vrai bonus de niveau (+1 a +25 par defaut selon INT/KNO, 99/99 -> +25) sur les 2 competences du metier.
 * - Retire proprement les bonus pretes si le coaching est coupe, si le citoyen change de poste ou sur ServerStoppingEvent.
 */
public final class PassiveCoachingManager {

    public record SkillPair(Skill primary, Skill secondary) {
        public String label() {
            return primary.name() + " / " + secondary.name();
        }
    }

    public record AppliedBonus(Skill primary, Skill secondary, int amount) {
    }

    public record CoachedWorker(
            int citizenId,
            String citizenName,
            String buildingName,
            String skillsLabel,
            int statBonus,
            double xpPerCycle,
            BlockPos buildingPos
    ) {
    }

    private static final Map<String, Boolean> ENABLED = new ConcurrentHashMap<>();
    private static final Map<String, List<CoachedWorker>> LAST_COACHED = new ConcurrentHashMap<>();
    private static final Map<String, Map<Integer, AppliedBonus>> APPLIED_BONUSES = new ConcurrentHashMap<>();

    private PassiveCoachingManager() {
    }

    public static boolean isEnabled(IColony colony) {
        return ENABLED.getOrDefault(ColonyFacade.keyOf(colony), true);
    }

    public static int maxCoachingBonus() {
        return GovernorConfig.SERVER_SPEC.isLoaded() ? GovernorConfig.SERVER.maxCoachingBonus.get() : 25;
    }

    public static int computeStatBonus(GovernorProfile profile) {
        if (profile == null) {
            return 1;
        }
        int cap = maxCoachingBonus();
        // Courbe v1.0 : +1 (1/1) -> +13 (50/50) -> +25 (99/99) par defaut
        return Math.min(cap, Math.max(1, 1 + (profile.intelligence() + profile.knowledge()) / 8));
    }

    public static double computeXpPerCycle(GovernorProfile profile) {
        if (profile == null) {
            return 1.2;
        }
        return 1.0 + (profile.intelligence() * 0.15) + (profile.knowledge() * 0.12);
    }

    public static void setEnabled(IColony colony, boolean enabled) {
        String key = ColonyFacade.keyOf(colony);
        ENABLED.put(key, enabled);
        if (!enabled) {
            revertColony(colony);
        }
    }

    public static boolean toggle(IColony colony) {
        String key = ColonyFacade.keyOf(colony);
        boolean next = !ENABLED.getOrDefault(key, true);
        ENABLED.put(key, next);
        if (!next) {
            revertColony(colony);
        }
        GovernorSavedData.saveColonySettings(colony);
        return next;
    }

    public static List<CoachedWorker> activeCoached(IColony colony) {
        return LAST_COACHED.getOrDefault(ColonyFacade.keyOf(colony), List.of());
    }

    /** Retourne le bonus temporaire actuellement prete a un citoyen sur une competence donnee. */
    public static int getAppliedBonus(IColony colony, int citizenId, Skill skill) {
        Map<Integer, AppliedBonus> map = APPLIED_BONUSES.get(ColonyFacade.keyOf(colony));
        if (map == null) {
            return 0;
        }
        AppliedBonus b = map.get(citizenId);
        if (b == null) {
            return 0;
        }
        return (b.primary() == skill || b.secondary() == skill) ? b.amount() : 0;
    }

    public static void applyPassiveCoaching(IColony colony, GovernorProfile profile) {
        String key = ColonyFacade.keyOf(colony);
        Optional<ICitizenData> govOpt = GovernorManager.getAssignedGovernor(colony);
        if (!isEnabled(colony) || govOpt.isEmpty()) {
            revertColony(colony);
            return;
        }

        int governorId = govOpt.get().getId();
        int statBonus = computeStatBonus(profile);
        double xpPerCycle = computeXpPerCycle(profile);
        Map<Integer, AppliedBonus> appliedMap = APPLIED_BONUSES.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
        Set<Integer> activeIds = new HashSet<>();
        List<CoachedWorker> coached = new ArrayList<>();

        if (colony.getCitizenManager() != null) {
            for (ICitizenData citizen : colony.getCitizenManager().getCitizens()) {
                if (citizen == null || citizen.getId() == governorId) {
                    continue;
                }
                IBuilding work = citizen.getWorkBuilding();
                if (work == null || citizen.getJob() == null) {
                    continue;
                }
                // Un Batisseur L0 en train de construire sa propre cabane est coachable ; les autres batiments exigent L1+
                if (!ColonyFacade.isBuiltAndActive(work) && !ColonyFacade.isBuilderBuilding(work)) {
                    continue;
                }

                SkillPair skills = skillsForBuilding(work);
                String bName = ColonyFacade.buildingDisplayName(work).getString();
                BlockPos bPos = work.getPosition();
                int cid = citizen.getId();
                activeIds.add(cid);

                ICitizenSkillHandler handler = citizen.getCitizenSkillHandler();
                if (handler != null) {
                    AppliedBonus prev = appliedMap.get(cid);
                    if (prev == null || prev.primary() != skills.primary()
                            || prev.secondary() != skills.secondary()
                            || prev.amount() != statBonus) {
                        if (prev != null) {
                            safeIncrement(handler, prev.primary(), -prev.amount());
                            safeIncrement(handler, prev.secondary(), -prev.amount());
                        }
                        safeIncrement(handler, skills.primary(), statBonus);
                        safeIncrement(handler, skills.secondary(), statBonus);
                        appliedMap.put(cid, new AppliedBonus(skills.primary(), skills.secondary(), statBonus));
                    }
                    handler.addXpToSkill(skills.primary(), xpPerCycle, citizen);
                    handler.addXpToSkill(skills.secondary(), xpPerCycle * 0.6, citizen);
                    citizen.markDirty(0);
                }

                coached.add(new CoachedWorker(
                        cid,
                        citizen.getName() != null ? citizen.getName() : "?",
                        bName,
                        skills.label(),
                        statBonus,
                        xpPerCycle,
                        bPos
                ));
            }
        }

        // Retirer proprement le bonus des citoyens qui ne travaillent plus
        if (!appliedMap.isEmpty()) {
            Map<Integer, ICitizenData> citizensById = indexCitizens(colony);
            List<Integer> toRemove = new ArrayList<>();
            for (Map.Entry<Integer, AppliedBonus> entry : appliedMap.entrySet()) {
                if (!activeIds.contains(entry.getKey())) {
                    ICitizenData citizen = citizensById.get(entry.getKey());
                    if (citizen != null && citizen.getCitizenSkillHandler() != null) {
                        AppliedBonus old = entry.getValue();
                        safeIncrement(citizen.getCitizenSkillHandler(), old.primary(), -old.amount());
                        safeIncrement(citizen.getCitizenSkillHandler(), old.secondary(), -old.amount());
                        citizen.markDirty(0);
                    }
                    toRemove.add(entry.getKey());
                }
            }
            for (Integer id : toRemove) {
                appliedMap.remove(id);
            }
        }

        LAST_COACHED.put(key, List.copyOf(coached));
    }

    /** Retire proprement tous les bonus de niveau pretes sur une colonie (sans toucher a l'XP acquise). */
    public static void revertColony(IColony colony) {
        if (colony == null) {
            return;
        }
        String key = ColonyFacade.keyOf(colony);
        Map<Integer, AppliedBonus> appliedMap = APPLIED_BONUSES.remove(key);
        LAST_COACHED.put(key, List.of());
        if (appliedMap == null || appliedMap.isEmpty()) {
            return;
        }
        Map<Integer, ICitizenData> citizensById = indexCitizens(colony);
        for (Map.Entry<Integer, AppliedBonus> entry : appliedMap.entrySet()) {
            ICitizenData citizen = citizensById.get(entry.getKey());
            if (citizen != null && citizen.getCitizenSkillHandler() != null) {
                AppliedBonus old = entry.getValue();
                safeIncrement(citizen.getCitizenSkillHandler(), old.primary(), -old.amount());
                safeIncrement(citizen.getCitizenSkillHandler(), old.secondary(), -old.amount());
                citizen.markDirty(0);
            }
        }
    }

    /** Appele sur ServerStoppingEvent (AVANT sauvegarde du monde) pour ne jamais figer de niveaux temporaires. */
    public static void revertAllColonies() {
        for (IColony colony : ColonyFacade.allColonies()) {
            revertColony(colony);
        }
    }

    private static Map<Integer, ICitizenData> indexCitizens(IColony colony) {
        Map<Integer, ICitizenData> map = new HashMap<>();
        if (colony.getCitizenManager() == null) {
            return map;
        }
        for (ICitizenData c : colony.getCitizenManager().getCitizens()) {
            if (c != null) {
                map.put(c.getId(), c);
            }
        }
        return map;
    }

    private static void safeIncrement(ICitizenSkillHandler handler, Skill skill, int delta) {
        if (delta == 0 || skill == null) {
            return;
        }
        if (delta < 0) {
            int current = handler.getLevel(skill);
            int actual = Math.max(delta, -(Math.max(0, current - 1)));
            if (actual != 0) {
                handler.incrementLevel(skill, actual);
            }
        } else {
            handler.incrementLevel(skill, delta);
        }
    }

    public static SkillPair skillsForBuilding(IBuilding building) {
        if (ColonyFacade.isBuilderBuilding(building)) return new SkillPair(Skill.Adaptability, Skill.Athletics);
        if (ColonyFacade.isCourierBuilding(building) || ColonyFacade.isWarehouseBuilding(building)) {
            return new SkillPair(Skill.Agility, Skill.Adaptability);
        }
        if (ColonyFacade.isGuardBuilding(building)) return new SkillPair(Skill.Stamina, Skill.Athletics);
        return skillsForBuilding(building != null ? building.getSchematicName() : "");
    }

    /** Retourne les 2 competences utiles du metier (jamais Skill.Intelligence par securite MineColonies). */
    public static SkillPair skillsForBuilding(String schematic) {
        String s = schematic != null ? schematic.toLowerCase(Locale.ROOT) : "";
        if (s.contains("miner") || s.contains("quarry")) return new SkillPair(Skill.Strength, Skill.Stamina);
        if (s.contains("lumberjack") || s.contains("forester")) return new SkillPair(Skill.Strength, Skill.Focus);
        if (s.contains("builder")) return new SkillPair(Skill.Adaptability, Skill.Athletics);
        if (s.contains("farmer") || s.contains("herder") || s.contains("fisher") || s.contains("plantation")) {
            return new SkillPair(Skill.Stamina, Skill.Athletics);
        }
        if (s.contains("delivery") || s.contains("courier") || s.contains("warehouse")) {
            return new SkillPair(Skill.Agility, Skill.Adaptability);
        }
        if (s.contains("guard") || s.contains("barracks") || s.contains("archery") || s.contains("combat")) {
            return new SkillPair(Skill.Stamina, Skill.Athletics);
        }
        if (s.contains("cook") || s.contains("baker") || s.contains("restaurant")) {
            return new SkillPair(Skill.Knowledge, Skill.Adaptability);
        }
        if (s.contains("hospital") || s.contains("library") || s.contains("university") || s.contains("school")) {
            return new SkillPair(Skill.Knowledge, Skill.Creativity);
        }
        if (s.contains("townhall")) {
            return new SkillPair(Skill.Knowledge, Skill.Adaptability);
        }
        return new SkillPair(Skill.Dexterity, Skill.Knowledge);
    }

    public static void resetAll() {
        ENABLED.clear();
        LAST_COACHED.clear();
        APPLIED_BONUSES.clear();
    }
}
