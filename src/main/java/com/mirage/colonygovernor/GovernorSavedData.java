package com.mirage.colonygovernor;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.core.AutonomyLevel;
import com.mirage.colonygovernor.core.ColonyFacade;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public class GovernorSavedData extends SavedData {
    private static final String DATA_NAME = "colonygovernor_data";

    // Format actuel : { "modes": { "dimension#id": "off|advise|auto" } }
    private static final String KEY_MODES = "modes";
    // Colonies dont le Gouverneur a coupe l'embauche automatique native (a restaurer en quittant ADVISE).
    private static final String KEY_NATIVE_SUPPRESSED = "nativeSuppressed";
    // Formats precedents, migres automatiquement en mode OFF :
    private static final String KEY_PAUSED = "paused";                // liste de "dimension#id"
    private static final String KEY_LEGACY_PAUSED = "pausedColonies"; // ids seuls (overworld suppose)
    private static final String LEGACY_DIMENSION = "minecraft:overworld";

    private final Map<String, AutonomyLevel> modes = new HashMap<>();
    private final Set<String> nativeSuppressed = new HashSet<>();

    public GovernorSavedData() {
    }

    private static AutonomyLevel defaultLevel() {
        return GovernorConfig.SERVER_SPEC.isLoaded()
                ? GovernorConfig.SERVER.defaultAutonomy.get()
                : AutonomyLevel.AUTO;
    }

    public static GovernorSavedData get(ServerLevel level) {
        ServerLevel overworld = level.getServer().overworld();
        return overworld.getDataStorage().computeIfAbsent(
                GovernorSavedData::load,
                GovernorSavedData::new,
                DATA_NAME
        );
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
        return data;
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
