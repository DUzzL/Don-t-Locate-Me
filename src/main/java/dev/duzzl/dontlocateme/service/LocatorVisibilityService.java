package dev.duzzl.dontlocateme.service;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.jetbrains.annotations.Nullable;

import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.players.StoredUserEntry;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.gamerules.GameRules;

import dev.duzzl.dontlocateme.data.LocatorPreferenceData;
import dev.duzzl.dontlocateme.data.PlayerLocatorPreference;

/**
 * All visibility logic lives here so commands and lifecycle events share one
 * implementation. Every mutation happens on the server thread.
 */
public final class LocatorVisibilityService {
	public static final double DEFAULT_TRANSMIT_RANGE = 60000000.0D;
	public static final Holder<Attribute> TRANSMIT_RANGE = Attributes.WAYPOINT_TRANSMIT_RANGE;

	private static final Logger LOGGER = LoggerFactory.getLogger("dontlocateme");

	private LocatorVisibilityService() {
	}

	public enum VisibilityResult {
		CHANGED,
		UNCHANGED
	}

	public record ResolvedPlayer(UUID uuid, String name) {
	}

	public static MinecraftServer serverOf(ServerPlayer player) {
		return player.level().getServer();
	}

	public static boolean isLocatorBarEnabled(MinecraftServer server) {
		return server.getGameRules().get(GameRules.LOCATOR_BAR);
	}

	/**
	 * Applies a saved preference when a player becomes available: on join, after
	 * respawn, and after changing dimensions.
	 */
	public static void applyPreference(ServerPlayer player, LocatorPreferenceData data) {
		UUID uuid = player.getUUID();
		PlayerLocatorPreference preference = data.get(uuid);
		if (preference == null) {
			return;
		}

		AttributeInstance attribute = transmitRange(player);
		if (attribute == null) {
			// Attribute not present on this entity: leave the record untouched so it is
			// applied on a later join instead of dropping or corrupting state.
			return;
		}

		String name = player.getGameProfile().name();
		if (preference.hidden()) {
			if (attribute.getBaseValue() != 0.0D) {
				attribute.setBaseValue(0.0D);
			}
			data.put(uuid, PlayerLocatorPreference.hidden(preference.restoreTransmitRange(), name));
		} else if (preference.pendingRestore()) {
			attribute.setBaseValue(restoreValue(preference));
			data.remove(uuid);
		}
	}

	/**
	 * Event entry point used by the lifecycle handlers. Contains every failure so
	 * the mod can never abort a player join, respawn, or dimension change.
	 */
	public static void safeApplyPreference(ServerPlayer player) {
		try {
			MinecraftServer server = serverOf(player);
			if (server == null) {
				return;
			}
			applyPreference(player, LocatorPreferenceData.get(server));
		} catch (Exception e) {
			LOGGER.warn("Could not apply locator preference for {}: {}", player.getGameProfile().name(), e.toString());
		}
	}

	public static VisibilityResult hidePlayer(MinecraftServer server, UUID uuid, @Nullable String cachedName) {
		LocatorPreferenceData data = LocatorPreferenceData.get(server);
		ServerPlayer online = server.getPlayerList().getPlayer(uuid);
		if (online != null) {
			return hideOnline(online, data);
		}
		return hideOffline(data, uuid, cachedName);
	}

	public static VisibilityResult showPlayer(MinecraftServer server, UUID uuid, @Nullable String cachedName) {
		LocatorPreferenceData data = LocatorPreferenceData.get(server);
		ServerPlayer online = server.getPlayerList().getPlayer(uuid);
		if (online != null) {
			return showOnline(online, data);
		}
		return showOffline(data, uuid, cachedName);
	}

	public static boolean isHidden(ServerPlayer player, LocatorPreferenceData data) {
		PlayerLocatorPreference preference = data.get(player.getUUID());
		return preference != null && preference.hidden();
	}

	public static boolean isHidden(UUID uuid, LocatorPreferenceData data) {
		PlayerLocatorPreference preference = data.get(uuid);
		return preference != null && preference.hidden();
	}

	public static Optional<ResolvedPlayer> resolveTarget(MinecraftServer server, String input) {
		UUID uuid = parseUuid(input);
		if (uuid != null) {
			return Optional.of(new ResolvedPlayer(uuid, bestName(server, uuid)));
		}

		PlayerList playerList = server.getPlayerList();

		ServerPlayer online = playerList.getPlayerByName(input);
		if (online != null) {
			return Optional.of(new ResolvedPlayer(online.getUUID(), online.getGameProfile().name()));
		}

		LocatorPreferenceData data = LocatorPreferenceData.get(server);
		for (Map.Entry<UUID, PlayerLocatorPreference> entry : data.preferences().entrySet()) {
			if (input.equals(entry.getValue().lastKnownName())) {
				return Optional.of(new ResolvedPlayer(entry.getKey(), input));
			}
		}

		Optional<NameAndId> known = findByName(playerList.getOps().getEntries(), input);
		if (known.isEmpty()) {
			known = findByName(playerList.getWhiteList().getEntries(), input);
		}
		return known.map(id -> new ResolvedPlayer(id.id(), id.name()));
	}

	public static CompletableFuture<Suggestions> suggestTargets(CommandSourceStack source, SuggestionsBuilder builder) {
		MinecraftServer server = source.getServer();
		Set<String> names = new TreeSet<>();

		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			names.add(player.getGameProfile().name());
		}

		LocatorPreferenceData data = LocatorPreferenceData.get(server);
		for (PlayerLocatorPreference preference : data.preferences().values()) {
			if (preference.lastKnownName() != null) {
				names.add(preference.lastKnownName());
			}
		}

		addKnownNames(names, server.getPlayerList().getOps().getEntries());
		addKnownNames(names, server.getPlayerList().getWhiteList().getEntries());

		for (String name : names) {
			builder.suggest(name);
		}
		return builder.buildFuture();
	}

	private static VisibilityResult hideOnline(ServerPlayer player, LocatorPreferenceData data) {
		UUID uuid = player.getUUID();
		String name = player.getGameProfile().name();
		AttributeInstance attribute = transmitRange(player);
		PlayerLocatorPreference existing = data.get(uuid);

		// Never replace a usable stored restore value, otherwise repeating /dontlocate hide
		// would overwrite the real restore value with 0.
		double restore = DEFAULT_TRANSMIT_RANGE;
		if (existing != null && isUsableRestore(existing.restoreTransmitRange())) {
			restore = existing.restoreTransmitRange();
		} else if (attribute != null && isUsableRestore(attribute.getBaseValue())) {
			restore = attribute.getBaseValue();
		}

		boolean wasHidden = existing != null && existing.hidden();
		if (attribute != null) {
			attribute.setBaseValue(0.0D);
		}
		data.put(uuid, PlayerLocatorPreference.hidden(restore, name));
		return wasHidden ? VisibilityResult.UNCHANGED : VisibilityResult.CHANGED;
	}

	private static VisibilityResult hideOffline(LocatorPreferenceData data, UUID uuid, @Nullable String cachedName) {
		PlayerLocatorPreference existing = data.get(uuid);
		boolean wasHidden = existing != null && existing.hidden();

		double restore = DEFAULT_TRANSMIT_RANGE;
		if (existing != null && isUsableRestore(existing.restoreTransmitRange())) {
			restore = existing.restoreTransmitRange();
		}

		String name = resolveName(cachedName, existing);
		data.put(uuid, PlayerLocatorPreference.hidden(restore, name));
		return wasHidden ? VisibilityResult.UNCHANGED : VisibilityResult.CHANGED;
	}

	private static VisibilityResult showOnline(ServerPlayer player, LocatorPreferenceData data) {
		UUID uuid = player.getUUID();
		AttributeInstance attribute = transmitRange(player);
		PlayerLocatorPreference existing = data.get(uuid);

		if (existing != null && (existing.hidden() || existing.pendingRestore())) {
			if (attribute != null) {
				attribute.setBaseValue(restoreValue(existing));
			}
			data.remove(uuid);
			return VisibilityResult.CHANGED;
		}

		if (existing != null) {
			data.remove(uuid);
		}

		// No hidden record but the range is 0: still restore the default so the command
		// fulfills its stated purpose.
		if (attribute != null && !isUsableRestore(attribute.getBaseValue())) {
			attribute.setBaseValue(DEFAULT_TRANSMIT_RANGE);
			return VisibilityResult.CHANGED;
		}
		return VisibilityResult.UNCHANGED;
	}

	private static VisibilityResult showOffline(LocatorPreferenceData data, UUID uuid, @Nullable String cachedName) {
		PlayerLocatorPreference existing = data.get(uuid);
		// Only a hidden record needs converting to pending restore; a record that is
		// already pending (or missing) means the player is already considered visible.
		if (existing == null || !existing.hidden()) {
			return VisibilityResult.UNCHANGED;
		}

		// Keep the restore value and mark it pending so it is applied on the next join,
		// since the player's saved entity data may still contain a range of 0.
		double restore = restoreValue(existing);
		String name = resolveName(cachedName, existing);
		data.put(uuid, PlayerLocatorPreference.pendingRestore(restore, name));
		return VisibilityResult.CHANGED;
	}

	private static double restoreValue(PlayerLocatorPreference preference) {
		double restore = preference.restoreTransmitRange();
		if (!isUsableRestore(restore)) {
			LOGGER.warn("Stored restore transmit range {} is invalid, falling back to {}", restore, DEFAULT_TRANSMIT_RANGE);
			return DEFAULT_TRANSMIT_RANGE;
		}
		return restore;
	}

	private static boolean isUsableRestore(double value) {
		return Double.isFinite(value) && value > 0.0D;
	}

	@Nullable
	private static AttributeInstance transmitRange(ServerPlayer player) {
		return player.getAttribute(TRANSMIT_RANGE);
	}

	private static String resolveName(@Nullable String cachedName, @Nullable PlayerLocatorPreference existing) {
		if (cachedName != null) {
			return cachedName;
		}
		return existing != null ? existing.lastKnownName() : null;
	}

	private static String bestName(MinecraftServer server, UUID uuid) {
		ServerPlayer online = server.getPlayerList().getPlayer(uuid);
		if (online != null) {
			return online.getGameProfile().name();
		}

		PlayerLocatorPreference preference = LocatorPreferenceData.get(server).get(uuid);
		if (preference != null && preference.lastKnownName() != null) {
			return preference.lastKnownName();
		}

		Optional<NameAndId> known = findById(server.getPlayerList().getOps().getEntries(), uuid);
		if (known.isEmpty()) {
			known = findById(server.getPlayerList().getWhiteList().getEntries(), uuid);
		}
		return known.map(NameAndId::name).orElse(uuid.toString());
	}

	private static Optional<NameAndId> findByName(Collection<? extends StoredUserEntry<NameAndId>> entries, String name) {
		for (StoredUserEntry<NameAndId> entry : entries) {
			NameAndId id = entry.getUser();
			if (id != null && name.equals(id.name())) {
				return Optional.of(id);
			}
		}
		return Optional.empty();
	}

	private static Optional<NameAndId> findById(Collection<? extends StoredUserEntry<NameAndId>> entries, UUID uuid) {
		for (StoredUserEntry<NameAndId> entry : entries) {
			NameAndId id = entry.getUser();
			if (id != null && uuid.equals(id.id())) {
				return Optional.of(id);
			}
		}
		return Optional.empty();
	}

	private static void addKnownNames(Set<String> names, Collection<? extends StoredUserEntry<NameAndId>> entries) {
		for (StoredUserEntry<NameAndId> entry : entries) {
			NameAndId id = entry.getUser();
			if (id != null) {
				names.add(id.name());
			}
		}
	}

	@Nullable
	private static UUID parseUuid(String input) {
		try {
			return UUID.fromString(input);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}
}
