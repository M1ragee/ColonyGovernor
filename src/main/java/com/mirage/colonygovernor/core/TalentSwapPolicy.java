package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.HiringMode;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.modules.IAssignsJob;
import com.minecolonies.api.colony.jobs.IJob;
import com.minecolonies.api.entity.citizen.citizenhandlers.ICitizenSkillHandler;
import com.mirage.colonygovernor.GovernorManager;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Echange intelligent de talents (mode ADVISE uniquement) :
 * Compare les vraies stats de base (hors bonus temporaire du Gouverneur) entre un ouvrier en poste
 * et les chomeurs disponibles ; propose un remplacement des qu'un candidat a au moins +6 points d'ecart.
 */
public final class TalentSwapPolicy implements GovernorPolicy {

    private static final int MIN_SCORE_GAIN = 6;

    @Override
    public String id() {
        return "talent_swap";
    }

    @Override
    public boolean adviseOnly() {
        return true;
    }

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        List<GovernorAction> actions = new ArrayList<>();
        int governorId = GovernorManager.getAssignedGovernor(colony).map(ICitizenData::getId).orElse(-1);

        List<ICitizenData> unemployed = new ArrayList<>();
        for (ICitizenData c : colony.getCitizenManager().getCitizens()) {
            if (c == null || c.getId() == governorId) {
                continue;
            }
            if (c.getJob() == null && c.getWorkBuilding() == null) {
                boolean isBaby = c.getEntity().map(e -> e.isBaby()).orElse(false);
                if (!isBaby) {
                    unemployed.add(c);
                }
            }
        }
        if (unemployed.isEmpty()) {
            return actions;
        }

        for (IBuilding building : colony.getServerBuildingManager().getBuildings().values()) {
            if (building == null || !building.isBuilt() || building.getAllAssignedCitizen().isEmpty()) {
                continue;
            }
            String schematic = building.getSchematicName() != null ? building.getSchematicName().toLowerCase(Locale.ROOT) : "";
            if (schematic.contains("townhall") || schematic.contains("builder")) {
                continue;
            }

            PassiveCoachingManager.SkillPair skills = PassiveCoachingManager.skillsForBuilding(schematic);
            String buildingName = ColonyFacade.buildingDisplayName(building).getString();

            for (ICitizenData worker : building.getAllAssignedCitizen()) {
                if (worker == null || worker.getId() == governorId) {
                    continue;
                }
                IJob<?> job = worker.getJob();
                if (job == null) {
                    continue;
                }
                IAssignsJob module = job.getWorkModule();
                if (module == null || module.getHiringMode() == HiringMode.MANUAL || module.getHiringMode() == HiringMode.LOCKED) {
                    continue;
                }

                int currentScore = baseScore(colony, worker, skills);
                ICitizenData bestCandidate = null;
                int bestScore = currentScore;

                for (ICitizenData cand : unemployed) {
                    int score = baseScore(colony, cand, skills);
                    if (score >= bestScore + MIN_SCORE_GAIN) {
                        bestScore = score;
                        bestCandidate = cand;
                    }
                }

                if (bestCandidate != null) {
                    int gain = bestScore - currentScore;
                    int oldId = worker.getId();
                    int newId = bestCandidate.getId();
                    String oldName = worker.getName() != null ? worker.getName() : "?";
                    String newName = bestCandidate.getName() != null ? bestCandidate.getName() : "?";

                    actions.add(new GovernorAction(
                            id(),
                            "swap:" + building.getPosition().asLong() + ":" + oldId + ":" + newId,
                            Component.translatable("com.colonygovernor.policy.talent_summary", oldName, newName, buildingName, gain),
                            Component.translatable("com.colonygovernor.policy.talent_title", buildingName),
                            Component.translatable("com.colonygovernor.policy.talent_target", newName, bestScore, oldName, currentScore),
                            Component.translatable("com.colonygovernor.policy.talent_why", gain, skills.label()),
                            42 + Math.min(20, gain),
                            c -> executeSwap(c, oldId, newId)
                    ));
                    // Une proposition d'echange max par cycle pour rester digeste
                    return actions;
                }
            }
        }
        return actions;
    }

    private static int baseScore(IColony colony, ICitizenData citizen, PassiveCoachingManager.SkillPair skills) {
        ICitizenSkillHandler h = citizen.getCitizenSkillHandler();
        if (h == null) {
            return 0;
        }
        int p = Math.max(0, h.getLevel(skills.primary()) - PassiveCoachingManager.getAppliedBonus(colony, citizen.getId(), skills.primary()));
        int s = Math.max(0, h.getLevel(skills.secondary()) - PassiveCoachingManager.getAppliedBonus(colony, citizen.getId(), skills.secondary()));
        return p * 2 + s;
    }

    private static int executeSwap(IColony colony, int oldWorkerId, int newCandidateId) {
        ICitizenData oldWorker = null;
        ICitizenData newCandidate = null;
        for (ICitizenData c : colony.getCitizenManager().getCitizens()) {
            if (c == null) continue;
            if (c.getId() == oldWorkerId) oldWorker = c;
            if (c.getId() == newCandidateId) newCandidate = c;
        }
        if (oldWorker == null || newCandidate == null || newCandidate.getJob() != null) {
            return 0;
        }
        IJob<?> job = oldWorker.getJob();
        if (job == null) {
            return 0;
        }
        IAssignsJob module = job.getWorkModule();
        if (module == null || module.getHiringMode() == HiringMode.MANUAL || module.getHiringMode() == HiringMode.LOCKED) {
            return 0;
        }
        module.removeCitizen(oldWorker);
        return module.assignCitizen(newCandidate) ? 1 : 0;
    }
}
