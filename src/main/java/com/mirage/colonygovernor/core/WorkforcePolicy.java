package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.GovernorManager;
import com.mirage.colonygovernor.GovernorManager.BuildingVacancyPlan;
import com.mirage.colonygovernor.GovernorManager.CandidatePreview;
import com.mirage.colonygovernor.plan.ColonyPlan;
import com.mirage.colonygovernor.plan.ColonyPlanEvaluator;
import com.mirage.colonygovernor.plan.ColonyPlanManager;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Premiere politique : affecter les citoyens sans emploi aux postes vacants, tries selon le ColonyPlan. */
public class WorkforcePolicy implements GovernorPolicy {

    @Override
    public String id() {
        return "workforce";
    }

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        if (state.unemployed() <= 0 || state.vacantSlots() <= 0) {
            return List.of();
        }

        ColonyPlan planConfig = ColonyPlanManager.activePlan();
        Set<String> activeStageKeys = ColonyPlanEvaluator.evaluate(colony).activeStageBuildingKeys();

        List<GovernorAction> actions = new ArrayList<>();
        for (BuildingVacancyPlan plan : GovernorManager.buildVacancyPlans(colony)) {
            BlockPos pos = plan.buildingPos();
            int level = Math.max(0, plan.building().getBuildingLevel());
            String schematic = plan.building().getSchematicName();
            String rawName = plan.building().getBuildingDisplayName();
            Component buildingName = (rawName != null && !rawName.isBlank())
                    ? Component.translatable(rawName)
                    : Component.literal(schematic != null ? schematic : "?");

            List<String> preferredNames = plan.candidates().stream()
                    .map(CandidatePreview::name)
                    .toList();

            String primarySkillName = plan.candidates().get(0).skillName();
            String skillShort = abbreviateSkill(primarySkillName);
            String whoText = formatCandidates(plan.candidates(), skillShort);

            int priority = computePriority(planConfig, activeStageKeys, schematic, plan.unbuiltBuilder());

            Component title = Component.translatable(
                    "com.colonygovernor.policy.workforce_title",
                    buildingName, level, pos.getX(), pos.getY(), pos.getZ()
            );
            Component target = skillShort.isEmpty()
                    ? Component.translatable("com.colonygovernor.policy.workforce_who_generic", whoText, plan.candidates().size())
                    : Component.translatable("com.colonygovernor.policy.workforce_who", whoText);
            Component reason = buildReason(plan, skillShort);
            Component summary = Component.translatable(
                    "com.colonygovernor.policy.workforce_building_detail",
                    whoText, buildingName, level, pos.getX(), pos.getY(), pos.getZ()
            );

            actions.add(new GovernorAction(
                    id(),
                    "building:" + pos.asLong(),
                    summary,
                    title,
                    target,
                    reason,
                    priority,
                    targetColony -> GovernorManager.assignToBuilding(targetColony, pos, preferredNames)
            ));
        }

        return actions;
    }

    private static int computePriority(ColonyPlan planConfig, Set<String> activeStageKeys,
                                       String schematic, boolean unbuiltBuilder) {
        int priority = planConfig.priorityForBuilding(schematic);
        if (unbuiltBuilder) {
            priority += 10;
        }
        if (schematic != null && !activeStageKeys.isEmpty()) {
            for (String key : activeStageKeys) {
                if (ColonyPlan.matchesBuilding(key, schematic, null)) {
                    priority += 15;
                    break;
                }
            }
        }
        return priority;
    }

    private static Component buildReason(BuildingVacancyPlan plan, String skillShort) {
        if (plan.unbuiltBuilder()) {
            return Component.translatable("com.colonygovernor.policy.workforce_why_builder", plan.totalUnemployed());
        }
        boolean empty = plan.assigned() == 0;
        if (!skillShort.isEmpty()) {
            String key = empty
                    ? "com.colonygovernor.policy.workforce_why_empty_skill"
                    : "com.colonygovernor.policy.workforce_why_vacant_skill";
            return Component.translatable(key, plan.assigned(), plan.maxSlots(), skillShort, plan.totalUnemployed());
        }
        String key = empty
                ? "com.colonygovernor.policy.workforce_why_empty"
                : "com.colonygovernor.policy.workforce_why_vacant";
        return Component.translatable(key, plan.assigned(), plan.maxSlots(), plan.totalUnemployed());
    }

    private static String formatCandidates(List<CandidatePreview> candidates, String skillShort) {
        if (candidates.isEmpty()) {
            return "-";
        }
        if (candidates.size() == 1) {
            CandidatePreview c = candidates.get(0);
            return skillShort.isEmpty()
                    ? c.name()
                    : c.name() + " (" + skillShort + " " + c.skillLevel() + ")";
        }

        StringBuilder sb = new StringBuilder();
        int shown = Math.min(2, candidates.size());
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            CandidatePreview c = candidates.get(i);
            sb.append(shortName(c.name()));
            if (!c.skillName().isEmpty()) {
                sb.append(" (").append(c.skillLevel()).append(")");
            }
        }
        int remaining = candidates.size() - shown;
        if (remaining > 0) {
            sb.append(" (+").append(remaining).append(")");
        }
        if (!skillShort.isEmpty()) {
            sb.append(" [").append(skillShort).append("]");
        }
        return sb.toString();
    }

    private static String shortName(String fullName) {
        if (fullName == null || fullName.isBlank()) {
            return "?";
        }
        String[] parts = fullName.trim().split("\\s+");
        if (parts.length < 2) {
            return parts[0];
        }
        return parts[0] + " " + parts[parts.length - 1].charAt(0) + ".";
    }

    private static String abbreviateSkill(String skillName) {
        if (skillName == null || skillName.isBlank()) {
            return "";
        }
        return switch (skillName) {
            case "Adaptability" -> "Adapt.";
            case "Agility" -> "Agil.";
            case "Athletics" -> "Athl.";
            case "Creativity" -> "Creat.";
            case "Dexterity" -> "Dext.";
            case "Intelligence" -> "Intel.";
            case "Knowledge" -> "Knowl.";
            case "Stamina" -> "Stam.";
            case "Strength" -> "Str.";
            default -> skillName;
        };
    }
}
