package com.mirage.colonygovernor.plan;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mirage.colonygovernor.ColonyGovernorMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Charge les plans de colonie depuis data/<namespace>/plans/*.json (defaut : colonygovernor:default). */
public class ColonyPlanManager extends SimpleJsonResourceReloadListener {

    private static final Gson GSON = new GsonBuilder().create();
    private static final ResourceLocation DEFAULT_ID =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "default");

    private static volatile ColonyPlan activePlan = ColonyPlan.builtInDefault();

    public ColonyPlanManager() {
        super(GSON, "plans");
    }

    public static ColonyPlan activePlan() {
        return activePlan;
    }

    @Override
    protected void apply(@NotNull Map<ResourceLocation, JsonElement> entries,
                         @NotNull ResourceManager resourceManager,
                         @NotNull ProfilerFiller profiler) {
        JsonElement chosen = entries.get(DEFAULT_ID);
        ResourceLocation chosenId = DEFAULT_ID;
        if (chosen == null && !entries.isEmpty()) {
            var first = entries.entrySet().iterator().next();
            chosenId = first.getKey();
            chosen = first.getValue();
        }

        if (chosen == null || !chosen.isJsonObject()) {
            activePlan = ColonyPlan.builtInDefault();
            ColonyGovernorMod.LOGGER.info("[Colony Governor] No datapack plan found; using built-in default plan.");
            return;
        }

        try {
            activePlan = parsePlan(chosen.getAsJsonObject());
            ColonyGovernorMod.LOGGER.info(
                    "[Colony Governor] Loaded colony plan '{}' ({} stage(s), {} workforce priorities).",
                    chosenId, activePlan.stages().size(), activePlan.workforcePriorities().size());
        } catch (RuntimeException e) {
            activePlan = ColonyPlan.builtInDefault();
            ColonyGovernorMod.LOGGER.error(
                    "[Colony Governor] Failed to parse colony plan '{}'; falling back to built-in default.",
                    chosenId, e);
        }
    }

    private static ColonyPlan parsePlan(JsonObject root) {
        Map<String, Integer> priorities = new LinkedHashMap<>();
        if (root.has("workforcePriorities") && root.get("workforcePriorities").isJsonObject()) {
            JsonObject prioObj = root.getAsJsonObject("workforcePriorities");
            for (Map.Entry<String, JsonElement> entry : prioObj.entrySet()) {
                if (entry.getValue().isJsonPrimitive() && entry.getValue().getAsJsonPrimitive().isNumber()) {
                    priorities.put(entry.getKey(), entry.getValue().getAsInt());
                }
            }
        }
        if (priorities.isEmpty()) {
            priorities.putAll(ColonyPlan.builtInDefault().workforcePriorities());
        }

        List<ColonyPlan.Stage> stages = new ArrayList<>();
        if (root.has("stages") && root.get("stages").isJsonArray()) {
            JsonArray stagesArr = root.getAsJsonArray("stages");
            for (JsonElement elem : stagesArr) {
                if (!elem.isJsonObject()) {
                    continue;
                }
                JsonObject stageObj = elem.getAsJsonObject();
                String id = getString(stageObj, "id", "stage_" + (stages.size() + 1));
                String name = getString(stageObj, "name", id);
                List<ColonyPlan.Goal> goals = new ArrayList<>();

                if (stageObj.has("goals") && stageObj.get("goals").isJsonArray()) {
                    for (JsonElement goalElem : stageObj.getAsJsonArray("goals")) {
                        if (!goalElem.isJsonObject()) {
                            continue;
                        }
                        JsonObject g = goalElem.getAsJsonObject();
                        String building = getString(g, "building", "");
                        if (building.isBlank()) {
                            continue;
                        }
                        String label = getString(g, "label", building);
                        int minLevel = g.has("minLevel") ? Math.max(1, g.get("minLevel").getAsInt()) : 1;
                        boolean requireStaffed = g.has("requireStaffed") && g.get("requireStaffed").getAsBoolean();
                        goals.add(new ColonyPlan.Goal(building, label, minLevel, requireStaffed));
                    }
                }
                if (!goals.isEmpty()) {
                    stages.add(new ColonyPlan.Stage(id, name, List.copyOf(goals)));
                }
            }
        }

        if (stages.isEmpty()) {
            stages.addAll(ColonyPlan.builtInDefault().stages());
        }

        return new ColonyPlan(Map.copyOf(priorities), List.copyOf(stages));
    }

    private static String getString(JsonObject obj, String key, String fallback) {
        if (!obj.has(key) || !obj.get(key).isJsonPrimitive()) {
            return fallback;
        }
        String val = obj.get(key).getAsString();
        return val != null && !val.isBlank() ? val : fallback;
    }
}
