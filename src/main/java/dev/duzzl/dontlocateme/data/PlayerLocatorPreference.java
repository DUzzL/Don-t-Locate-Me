package dev.duzzl.dontlocateme.data;

import java.util.Optional;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * The saved locator preference for a single player, keyed by UUID.
 *
 * @param hidden               whether the player wants to be hidden from the locator bar
 * @param restoreTransmitRange the base value to restore when the player is shown again
 * @param pendingRestore       whether the restore value still needs to be applied on the next join
 * @param lastKnownName        the last known name, used to resolve and display offline targets
 */
public record PlayerLocatorPreference(
	boolean hidden,
	double restoreTransmitRange,
	boolean pendingRestore,
	@Nullable String lastKnownName
) {
	public static final Codec<PlayerLocatorPreference> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Codec.BOOL.fieldOf("hidden").forGetter(PlayerLocatorPreference::hidden),
		Codec.DOUBLE.fieldOf("restoreTransmitRange").forGetter(PlayerLocatorPreference::restoreTransmitRange),
		Codec.BOOL.fieldOf("pendingRestore").forGetter(PlayerLocatorPreference::pendingRestore),
		Codec.STRING.optionalFieldOf("lastKnownName").forGetter(preference -> Optional.ofNullable(preference.lastKnownName()))
	).apply(instance, (hidden, restore, pending, name) ->
		new PlayerLocatorPreference(hidden, restore, pending, name.orElse(null))));

	public static PlayerLocatorPreference hidden(double restoreTransmitRange, @Nullable String lastKnownName) {
		return new PlayerLocatorPreference(true, restoreTransmitRange, false, lastKnownName);
	}

	public static PlayerLocatorPreference pendingRestore(double restoreTransmitRange, @Nullable String lastKnownName) {
		return new PlayerLocatorPreference(false, restoreTransmitRange, true, lastKnownName);
	}
}
