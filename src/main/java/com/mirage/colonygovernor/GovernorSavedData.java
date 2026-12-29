package com.mirage.colonygovernor;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.ArchitectPolicy;
import com.mirage.colonygovernor.core.AutonomyLevel;
import com.mirage.colonygovernor.core.BlueprintArchitect;
import com.mirage.colonygovernor.core.ColonyDistricts;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.core.GovernorDoctrine;
import com.mirage.colonygovernor.core.GovernorQuestManager;
import com.mirage.colonygovernor.core.OverloadBoostManager;
import com.mirage.colonygovernor.core.PassiveCoachingManager;
import com.mirage.colonygovernor.core.RoadBuilder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class GovernorSavedData extends SavedData {
    private static final String DATA_NAME = "colonygovernor_data";

    private static final String KEY_MODES = "modes";
    private static final String KEY_NATIVE_SUPPRESSED = "nativeSuppressed";
    private static final String KEY_PAUSED = "paused";
    private static final String KEY_LEGACY_PAUSED = "pausedColonies";
    private static final String LEGACY_DIMENSION = "minecraft:overworld";

    private static final String KEY_COACHING = "coachingEnabled";
    private static final String KEY_BOOST_ENABLED = "boostEnabled";
    private static final String KEY_AUTO_PLACE = "autoPlaceEnabled";
    private static final String KEY_AUTO_PATHS = "autoPathsEnabled";
    private static final String KEY_AUTO_CLAIM = "autoClaimEnabled";
    private static final String KEY_PATH_WIDTHS = "pathWidths";
    private static final String KEY_QUESTS = "quests";
    private static final String KEY_DOCTRINES = "doctrines";
    private static final String KEY_CUSTOM_WEIGHTS = "customWeights";
    private static final String KEY_DISTRICT_ANGLES = "districtAngles";

    private static final Set<String> LOADED_COLONIES = ConcurrentHashMap.newKeySet();

    private final Map<String, AutonomyLevel> modes = new HashMap<>();
    private final Set<String> nativeSuppressed = new HashSet<>();
    private final Map<String, Boolean> coachingEnabled = new HashMap<>();
    private final Map<String, Boolean> boostEnabled = new HashMap<>();
    private final Map<String, Boolean> autoPlaceEnabled = new HashMap<>();
    private final Map<String, Boolean> autoPathsEnabled = new HashMap<>();
    private final Map<String, Boolean> autoClaimEnabled = new HashMap<>();
    private final Map<String, Integer> pathWidths = new HashMap<>();
    private final Map<String, List<SavedQuest>> questsByColony = new HashMap<>();
    private final Map<String, String> doctrines = new HashMap<>();
    private final Map<String, int[]> customWeights = new HashMap<>();
    private final Map<String, Integer> districtAngles = new HashMap<>();

    public record SavedQuest(
            int id,
            String dedupKey,
            String itemId,
            int amount,
            String reasonJson,
            long createdTick
    ) {
    }

    public GovernorSavedData() {
    }

    private static AutonomyLevel defaultLevel() {
        return GovernorConfig.SERVER_SPEC.isLoaded()
                ? GovernorConfig.SERVER.defaultAutonomy.get()
                : AutonomyLevel.AUTO;
    }

    private static boolean defaultAutoPlace() {
        return !GovernorConfig.SERVER_SPEC.isLoaded() || GovernorConfig.SERVER.autoPlaceBuildings.get();
    }

    private static boolean defaultAutoPaths() {
        return !GovernorConfig.SERVER_SPEC.isLoaded() || GovernorConfig.SERVER.autoBuildPaths.get();
    }

    private static boolean defaultAutoClaim() {
        return !GovernorConfig.SERVER_SPEC.isLoaded() || GovernorConfig.SERVER.autoClaimChunks.get();
    }

    private static boolean defaultBoostEnabled() {
        return !GovernorConfig.SERVER_SPEC.isLoaded() || GovernorConfig.SERVER.enableOverloadBoost.get();
    }

    public static void clearLoadedCache() {
        LOADED_COLONIES.clear();
    }

    public static GovernorSavedData get(ServerLevel level) {
        ServerLevel overworld = level.getServer().overworld();
        return overworld.getDataStorage().computeIfAbsent(
                GovernorSavedData::load,
                GovernorSavedData::new,
                DATA_NAME
        );
    }

    public static void syncFromDiskIfNeeded(IColony colony) {
        if (colony == null || !(colony.getWorld() instanceof ServerLevel level)) {
            return;
        }
        String key = ColonyFacade.keyOf(colony);
        if (!LOADED_COLONIES.add(key)) {
            return;
        }
        GovernorSavedData data = get(level);
        PassiveCoachingManager.setEnabled(colony, data.coachingEnabled.getOrDefault(key, true));
        OverloadBoostManager.setEnabled(colony, data.boostEnabled.getOrDefault(key, defaultBoostEnabled()));
        ArchitectPolicy.setAutoPlaceEnabled(colony, data.autoPlaceEnabled.getOrDefault(key, defaultAutoPlace()));
        RoadBuilder.setAutoPathsEnabled(colony, data.autoPathsEnabled.getOrDefault(key, defaultAutoPaths()));
        BlueprintArchitect.setAutoClaimEnabled(colony, data.autoClaimEnabled.getOrDefault(key, defaultAutoClaim()));
        if (data.pathWidths.containsKey(key)) {
            RoadBuilder.setPathWidth(colony, data.pathWidths.get(key));
        }
        GovernorDoctrine.setPresetInternal(colony, GovernorDoctrine.Preset.fromId(data.doctrines.get(key)));
        if (data.customWeights.containsKey(key)) {
            GovernorDoctrine.setCustomWeightsInternal(colony, data.customWeights.get(key));
        }
        if (data.districtAngles.containsKey(key)) {
            ColonyDistricts.setBaseAngleInternal(colony, data.districtAngles.get(key));
        }

        List<SavedQuest> savedQuests = data.questsByColony.get(key);
        if (savedQuests != null && !savedQuests.isEmpty()) {
            List<GovernorQuestManager.RequisitionQuest> restored = new ArrayList<>();
            for (SavedQuest sq : savedQuests) {
                ResourceLocation rl = ResourceLocation.tryParse(sq.itemId());
                if (rl == null) continue;
                Component reason;
                try {
                    reason = Component.Serializer.fromJson(sq.reasonJson());
                    if (reason == null) reason = Component.empty();
                } catch (RuntimeException e) {
                    reason = Component.empty();
                }
                var item = net.minecraftforge.registries.ForgeRegistries.ITEMS.getValue(rl);
                Component itemName = item != null ? item.getDescription() : Component.literal(sq.itemId());
                restored.add(new GovernorQuestManager.RequisitionQuest(
                        sq.id(), sq.dedupKey(), rl, sq.amount(), itemName, reason, sq.createdTick()
                ));
            }
            GovernorQuestManager.restoreQuests(colony, restored);
        }
    }

    public static void saveColonySettings(IColony colony) {
        if (colony == null || !(colony.getWorld() instanceof ServerLevel level)) {
            return;
        }
        String key = ColonyFacade.keyOf(colony);
        GovernorSavedData data = get(level);
        boolean changed = false;
        changed |= putBool(data.coachingEnabled, key, PassiveCoachingManager.isEnabled(colony));
        changed |= putBool(data.boostEnabled, key, OverloadBoostManager.isEnabled(colony));
        changed |= putBool(data.autoPlaceEnabled, key, ArchitectPolicy.isAutoPlaceEnabled(colony));
        changed |= putBool(data.autoPathsEnabled, key, RoadBuilder.isAutoPathsEnabled(colony));
        changed |= putBool(data.autoClaimEnabled, key, BlueprintArchitect.isAutoClaimEnabled(colony));
        int pw = RoadBuilder.getPathWidth(colony);
        Integer prevPw = data.pathWidths.put(key, pw);
        if (prevPw == null || prevPw != pw) changed = true;

        String dId = GovernorDoctrine.getPreset(colony).id();
        if (!dId.equals(data.doctrines.put(key, dId))) changed = true;
        int[] w = GovernorDoctrine.getCustomWeights(colony);
        int[] prevW = data.customWeights.get(key);
        if (!java.util.Arrays.equals(prevW, w)) {
            data.customWeights.put(key, w);
            changed = true;
        }
        int angle = ColonyDistricts.getBaseAngle(colony);
        if (angle >= 0) {
            Integer prevA = data.districtAngles.put(key, angle);
            if (prevA == null || prevA != angle) changed = true;
        }
        if (changed) {
            data.setDirty();
        }
    }

    public static void saveColonyQuests(IColony colony) {
        if (colony == null || !(colony.getWorld() instanceof ServerLevel level)) {
            return;
        }
        String key = ColonyFacade.keyOf(colony);
        GovernorSavedData data = get(level);
        List<SavedQuest> serialized = new ArrayList<>();
        for (GovernorQuestManager.RequisitionQuest q : GovernorQuestManager.activeQuests(colony)) {
            serialized.add(new SavedQuest(
                    q.id(),
                    q.dedupKey(),
                    q.itemId().toString(),
                    q.amount(),
                    Component.Serializer.toJson(q.reason()),
                    q.createdTick()
            ));
        }
        if (serialized.isEmpty()) {
            data.questsByColony.remove(key);
        } else {
            data.questsByColony.put(key, serialized);
        }
        data.setDirty();
    }

    private static boolean putBool(Map<String, Boolean> map, String key, boolean value) {
        Boolean prev = map.put(key, value);
        return prev == null || prev != value;
    }

    public static GovernorSavedData load(CompoundTag tag) {
        GovernorSavedData data = new GovernorSavedData();
        AutonomyLevel fallback = defaultLevel();

        CompoundTag modesTag = tag.getCompound(KEY_MODES);
        for (String key : modesTag.getAllKeys()) {
            data.modes.put(key, AutonomyLevel.fromId(modesTag.getString(key), fallback));
        }

        ListTag suppressed = tag.getList(KEY_NATIVE_SUPPRESSED, Tag.TAG_STRING);
        for (int i = 0; i < suppressed.size(); i++) {
            data.nativeSuppressed.add(suppressed.getString(i));
        }

        ListTag paused = tag.getList(KEY_PAUSED, Tag.TAG_STRING);
        for (int i = 0; i < paused.size(); i++) {
            data.modes.putIfAbsent(paused.getString(i), AutonomyLevel.OFF);
        }
        for (int id : tag.getIntArray(KEY_LEGACY_PAUSED)) {
            data.modes.putIfAbsent(LEGACY_DIMENSION + "#" + id, AutonomyLevel.OFF);
        }

        loadBoolMap(tag.getCompound(KEY_COACHING), data.coachingEnabled);
        loadBoolMap(tag.getCompound(KEY_BOOST_ENABLED), data.boostEnabled);
        loadBoolMap(tag.getCompound(KEY_AUTO_PLACE), data.autoPlaceEnabled);
        loadBoolMap(tag.getCompound(KEY_AUTO_PATHS), data.autoPathsEnabled);
        loadBoolMap(tag.getCompound(KEY_AUTO_CLAIM), data.autoClaimEnabled);

        CompoundTag pwTag = tag.getCompound(KEY_PATH_WIDTHS);
        for (String k : pwTag.getAllKeys()) {
            data.pathWidths.put(k, pwTag.getInt(k));
        }
        CompoundTag docTag = tag.getCompound(KEY_DOCTRINES);
        for (String k : docTag.getAllKeys()) {
            data.doctrines.put(k, docTag.getString(k));
        }
        CompoundTag wTag = tag.getCompound(KEY_CUSTOM_WEIGHTS);
        for (String k : wTag.getAllKeys()) {
            int[] arr = wTag.getIntArray(k);
            if (arr.length == 5) data.customWeights.put(k, arr);
        }
        CompoundTag angTag = tag.getCompound(KEY_DISTRICT_ANGLES);
        for (String k : angTag.getAllKeys()) {
            data.districtAngles.put(k, angTag.getInt(k));
        }

        CompoundTag questsRoot = tag.getCompound(KEY_QUESTS);
        for (String key : questsRoot.getAllKeys()) {
            ListTag qList = questsRoot.getList(key, Tag.TAG_COMPOUND);
            List<SavedQuest> parsed = new ArrayList<>();
            for (int i = 0; i < qList.size(); i++) {
                CompoundTag qt = qList.getCompound(i);
                parsed.add(new SavedQuest(
                        qt.getInt("id"),
                        qt.getString("key"),
                        qt.getString("item"),
                        Math.max(1, qt.getInt("amount")),
                        qt.getString("reason"),
                        qt.getLong("tick")
                ));
            }
            if (!parsed.isEmpty()) {
                data.questsByColony.put(key, parsed);
            }
        }
        return data;
    }

    private static void loadBoolMap(CompoundTag src, Map<String, Boolean> dst) {
        for (String k : src.getAllKeys()) {
            dst.put(k, src.getBoolean(k));
        }
    }

    private static CompoundTag saveBoolMap(Map<String, Boolean> src) {
        CompoundTag dst = new CompoundTag();
        for (Map.Entry<String, Boolean> e : src.entrySet()) {
            dst.putBoolean(e.getKey(), e.getValue());
        }
        return dst;
    }

    @NotNull
    @Override
    public CompoundTag save(@NotNull CompoundTag tag) {
        CompoundTag modesTag = new CompoundTag();
        for (Map.Entry<String, AutonomyLevel> entry : modes.entrySet()) {
            modesTag.putString(entry.getKey(), entry.getValue().id());
        }
        tag.put(KEY_MODES, modesTag);

        ListTag suppressed = new ListTag();
        for (String key : nativeSuppressed) {
            suppressed.add(StringTag.valueOf(key));
        }
        tag.put(KEY_NATIVE_SUPPRESSED, suppressed);

        tag.put(KEY_COACHING, saveBoolMap(coachingEnabled));
        tag.put(KEY_BOOST_ENABLED, saveBoolMap(boostEnabled));
        tag.put(KEY_AUTO_PLACE, saveBoolMap(autoPlaceEnabled));
        tag.put(KEY_AUTO_PATHS, saveBoolMap(autoPathsEnabled));
        tag.put(KEY_AUTO_CLAIM, saveBoolMap(autoClaimEnabled));

        CompoundTag pwTag = new CompoundTag();
        for (Map.Entry<String, Integer> e : pathWidths.entrySet()) {
            pwTag.putInt(e.getKey(), e.getValue());
        }
        tag.put(KEY_PATH_WIDTHS, pwTag);

        CompoundTag docTag = new CompoundTag();
        for (Map.Entry<String, String> e : doctrines.entrySet()) {
            docTag.putString(e.getKey(), e.getValue());
        }
        tag.put(KEY_DOCTRINES, docTag);

        CompoundTag wTag = new CompoundTag();
        for (Map.Entry<String, int[]> e : customWeights.entrySet()) {
            wTag.putIntArray(e.getKey(), e.getValue());
        }
        tag.put(KEY_CUSTOM_WEIGHTS, wTag);

        CompoundTag angTag = new CompoundTag();
        for (Map.Entry<String, Integer> e : districtAngles.entrySet()) {
            angTag.putInt(e.getKey(), e.getValue());
        }
        tag.put(KEY_DISTRICT_ANGLES, angTag);

        CompoundTag questsRoot = new CompoundTag();
        for (Map.Entry<String, List<SavedQuest>> e : questsByColony.entrySet()) {
            ListTag qList = new ListTag();
            for (SavedQuest sq : e.getValue()) {
                CompoundTag qt = new CompoundTag();
                qt.putInt("id", sq.id());
                qt.putString("key", sq.dedupKey());
                qt.putString("item", sq.itemId());
                qt.putInt("amount", sq.amount());
                qt.putString("reason", sq.reasonJson());
                qt.putLong("tick", sq.createdTick());
                qList.add(qt);
            }
            questsRoot.put(e.getKey(), qList);
        }
        tag.put(KEY_QUESTS, questsRoot);
        return tag;
    }

    public AutonomyLevel getLevel(IColony colony) {
        return modes.getOrDefault(ColonyFacade.keyOf(colony), defaultLevel());
    }

    public void setLevel(IColony colony, AutonomyLevel level) {
        modes.put(ColonyFacade.keyOf(colony), level);
        setDirty();
    }

    public boolean isNativeSuppressed(IColony colony) {
        return nativeSuppressed.contains(ColonyFacade.keyOf(colony));
    }

    public void setNativeSuppressed(IColony colony, boolean suppressed) {
        boolean changed = suppressed
                ? nativeSuppressed.add(ColonyFacade.keyOf(colony))
                : nativeSuppressed.remove(ColonyFacade.keyOf(colony));
        if (changed) {
            setDirty();
        }
    }
}
