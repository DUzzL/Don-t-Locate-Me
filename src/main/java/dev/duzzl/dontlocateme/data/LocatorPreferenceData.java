package dev.duzzl.dontlocateme.data;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * Server-wide saved data holding every player's locator preference, stored in the
 * Overworld's data storage so it survives restarts and applies to all dimensions.
 */
public class LocatorPreferenceData extends SavedData {
	private static final Codec<Map<UUID, PlayerLocatorPreference>> PREFERENCES_CODEC =
		Codec.unboundedMap(Codec.STRING, PlayerLocatorPreference.CODEC)
			.xmap(LocatorPreferenceData::parsePreferences, LocatorPreferenceData::serializePreferences);

	private static final Codec<LocatorPreferenceData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		PREFERENCES_CODEC.fieldOf("preferences").forGetter(data -> data.preferences)
	).apply(instance, LocatorPreferenceData::new));

	public static final SavedDataType<LocatorPreferenceData> TYPE = new SavedDataType<>(
		Identifier.fromNamespaceAndPath("dontlocateme", "preferences"),
		LocatorPreferenceData::new,
		CODEC,
		DataFixTypes.SAVED_DATA_GAME_RULES
	);

	private final Map<UUID, PlayerLocatorPreference> preferences = new HashMap<>();

	private LocatorPreferenceData() {
	}

	private LocatorPreferenceData(Map<UUID, PlayerLocatorPreference> preferences) {
		this.preferences.putAll(preferences);
	}

	public static LocatorPreferenceData get(MinecraftServer server) {
		return server.overworld().getDataStorage().computeIfAbsent(TYPE);
	}

	public Map<UUID, PlayerLocatorPreference> preferences() {
		return preferences;
	}

	@Nullable
	public PlayerLocatorPreference get(UUID uuid) {
		return preferences.get(uuid);
	}

	public void put(UUID uuid, PlayerLocatorPreference preference) {
		PlayerLocatorPreference previous = preferences.put(uuid, preference);
		if (!preference.equals(previous)) {
			setDirty();
		}
	}

	public void remove(UUID uuid) {
		if (preferences.remove(uuid) != null) {
			setDirty();
		}
	}

	private static Map<UUID, PlayerLocatorPreference> parsePreferences(Map<String, PlayerLocatorPreference> input) {
		Map<UUID, PlayerLocatorPreference> result = new HashMap<>();
		for (Map.Entry<String, PlayerLocatorPreference> entry : input.entrySet()) {
			try {
				result.put(UUID.fromString(entry.getKey()), entry.getValue());
			} catch (IllegalArgumentException ignored) {
				// Skip keys that are not valid UUIDs instead of failing the whole load.
			}
		}
		return result;
	}

	private static Map<String, PlayerLocatorPreference> serializePreferences(Map<UUID, PlayerLocatorPreference> input) {
		Map<String, PlayerLocatorPreference> result = new HashMap<>();
		for (Map.Entry<UUID, PlayerLocatorPreference> entry : input.entrySet()) {
			result.put(entry.getKey().toString(), entry.getValue());
		}
		return result;
	}
}
