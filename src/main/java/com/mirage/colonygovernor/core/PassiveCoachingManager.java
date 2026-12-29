package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.jobs.IJob;
import com.minecolonies.api.entity.citizen.Skill;
import com.minecolonies.api.entity.citizen.citizenhandlers.ICitizenSkillHandler;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.GovernorManager;
import com.mirage.colonygovernor.GovernorSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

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
 * Coaching passif permanent (v1.5) :
 * - Parcourt directement les citoyens ayant un vrai poste (citizen.getWorkBuilding() != null && citizen.getJob() != null).
 * - Accorde un vrai bonus de niveau (+1 a +25 par defaut selon INT/KNO, 99/99 -> +25) sur les 2 competences du metier.
 * - Expose le vrai nom traduit du metier (jobName) et des 2 competences boostees (skillsDisplay) pour l'UI sur 2 lignes.
 * - Retire proprement les bonus pretes si le coaching est coupe, si le citoyen change de poste ou sur ServerStoppingEvent.
 */
public final class PassiveCoachingManager {

    public record SkillPair(Skill primary, Skill secondary) {
        public String label() {
            return primary.name() + " / " + secondary.name();
        }

        public Component displayComponent() {
            return Component.translatable(
                    "com.colonygovernor.skill.pair",
                    skillComponent(primary),
                    skillComponent(secondary)
            );
        }
    }

    public record AppliedBonus(Skill primary, Skill secondary, int amount) {
    }

    public record CoachedWorker(
            int citizenId,
            String citizenName,
            String buildingName,
            Component jobName,
            String skillsLabel,
            Component skillsDisplay,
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

    public static Component skillComponent(Skill skill) {
        if (skill == null) {
            return Component.literal("?");
        }
        return Component.translatable("com.colonygovernor.skill." + skill.name().toLowerCase(Locale.ROOT));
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
                IJob<?> job = citizen.getJob();
                if (work == null || job == null) {
                    continue;
                }
                if (!ColonyFacade.isBuiltAndActive(work) && !ColonyFacade.isBuilderBuilding(work)) {
                    continue;
                }

                SkillPair skills = skillsForBuilding(work);
                Component bComp = ColonyFacade.buildingDisplayName(work);
                String bName = bComp.getString();
                Component jobComp = resolveJobComponent(job, bComp);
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
                        jobComp,
                        skills.label(),
                        skills.displayComponent(),
                        statBonus,
                        xpPerCycle,
                        bPos
                ));
            }
        }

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

    private static Component resolveJobComponent(IJob<?> job, Component fallbackBuildingName) {
        if (job != null) {
            String desc = job.getNameTagDescription();
            if (desc != null && !desc.isBlank()) {
                return desc.contains(".") ? Component.translatable(desc) : Component.literal(desc);
            }
        }
        return fallbackBuildingName != null ? fallbackBuildingName : Component.literal("-");
    }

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
