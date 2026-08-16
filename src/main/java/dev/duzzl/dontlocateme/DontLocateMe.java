package dev.duzzl.dontlocateme;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.duzzl.dontlocateme.command.DontLocateCommand;
import dev.duzzl.dontlocateme.service.LocatorVisibilityService;

public class DontLocateMe implements ModInitializer {
	public static final String MOD_ID = "dontlocateme";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		CommandRegistrationCallback.EVENT.register(DontLocateCommand::register);

		// All lifecycle handlers funnel through safeApplyPreference, which contains
		// every error so a bad record or transient server state can never abort a
		// player's join, respawn, or dimension change (Fabric events do not catch
		// listener exceptions).
		ServerPlayerEvents.JOIN.register(LocatorVisibilityService::safeApplyPreference);
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) ->
			LocatorVisibilityService.safeApplyPreference(newPlayer));
		ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) ->
			LocatorVisibilityService.safeApplyPreference(player));

		LOGGER.info("Don't Locate Me! initialized");
	}
}
