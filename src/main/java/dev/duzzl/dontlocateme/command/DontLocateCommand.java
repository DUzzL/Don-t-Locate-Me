package dev.duzzl.dontlocateme.command;

import java.util.Optional;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;

import dev.duzzl.dontlocateme.data.LocatorPreferenceData;
import dev.duzzl.dontlocateme.permission.ModPermissions;
import dev.duzzl.dontlocateme.service.LocatorVisibilityService;
import dev.duzzl.dontlocateme.service.LocatorVisibilityService.ResolvedPlayer;
import dev.duzzl.dontlocateme.service.LocatorVisibilityService.VisibilityResult;

public final class DontLocateCommand {
	private static final String TARGET_ARGUMENT = "player";

	private static final Component PLAYER_ONLY =
		Component.literal("This command can only be used by a player.").withStyle(ChatFormatting.RED);
	private static final Component NO_PERMISSION =
		Component.literal("You do not have permission to use this command.").withStyle(ChatFormatting.RED);
	private static final Component LOCATOR_BAR_DISABLED =
		Component.literal("The player locator bar is disabled globally on this server.").withStyle(ChatFormatting.RED);
	private static final Component UNKNOWN_PLAYER =
		Component.literal("Could not find a known player with that name or UUID.").withStyle(ChatFormatting.RED);
	private static final Component USAGE =
		Component.literal("Usage: /dontlocate <show|hide|status> [player]").withStyle(ChatFormatting.GRAY);

	private DontLocateCommand() {
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher, CommandBuildContext context, Commands.CommandSelection environment) {
		dispatcher.register(
			Commands.literal("dontlocate")
				.executes(DontLocateCommand::usage)
				.then(selfAndAdminNode("show", DontLocateCommand::showSelf, DontLocateCommand::showTarget))
				.then(selfAndAdminNode("hide", DontLocateCommand::hideSelf, DontLocateCommand::hideTarget))
				.then(selfAndAdminNode("status", DontLocateCommand::statusSelf, DontLocateCommand::statusTarget))
		);
	}

	private static LiteralArgumentBuilder<CommandSourceStack> selfAndAdminNode(
		String name,
		Command<CommandSourceStack> self,
		Command<CommandSourceStack> admin
	) {
		return Commands.literal(name)
			.executes(self)
			.then(Commands.argument(TARGET_ARGUMENT, StringArgument.word())
				.suggests(SuggestionProviders.serverOnly(
					(server, context, builder) -> LocatorVisibilityService.suggestTargets(server, builder)))
				.requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
				.executes(admin));
	}

	private static int usage(CommandContext<CommandSourceStack> context) {
		context.getSource().sendSuccess(() -> USAGE, false);
		return 1;
	}

	private static int showSelf(CommandContext<CommandSourceStack> context) {
		return runSelf(context, Operation.SHOW);
	}

	private static int hideSelf(CommandContext<CommandSourceStack> context) {
		return runSelf(context, Operation.HIDE);
	}

	private static int statusSelf(CommandContext<CommandSourceStack> context) {
		return runSelf(context, Operation.STATUS);
	}

	private static int runSelf(CommandContext<CommandSourceStack> context, Operation operation) {
		CommandSourceStack source = context.getSource();

		ServerPlayer player = source.getPlayer();
		if (player == null) {
			source.sendFailure(PLAYER_ONLY);
			return 0;
		}

		if (!ModPermissions.canUseSelfCommands(source)) {
			source.sendFailure(NO_PERMISSION);
			return 0;
		}

		if (!LocatorVisibilityService.isLocatorBarEnabled(source.getServer())) {
			source.sendFailure(LOCATOR_BAR_DISABLED);
			return 0;
		}

		switch (operation) {
			case SHOW -> {
				VisibilityResult result = LocatorVisibilityService.showPlayer(source.getServer(), player.getUUID(), player.getGameProfile().name());
				if (result == VisibilityResult.CHANGED) {
					source.sendSuccess(() -> Component.literal("You are now visible on the player locator bar.").withStyle(ChatFormatting.GREEN), false);
				} else {
					source.sendSuccess(() -> sentence("You are already ", "visible", ChatFormatting.GREEN, " on the player locator bar."), false);
				}
			}
			case HIDE -> {
				VisibilityResult result = LocatorVisibilityService.hidePlayer(source.getServer(), player.getUUID(), player.getGameProfile().name());
				if (result == VisibilityResult.CHANGED) {
					source.sendSuccess(() -> Component.literal("You are now hidden from the player locator bar.").withStyle(ChatFormatting.YELLOW), false);
				} else {
					source.sendSuccess(() -> sentence("You are already ", "hidden", ChatFormatting.YELLOW, " from the player locator bar."), false);
				}
			}
			case STATUS -> {
				LocatorPreferenceData data = LocatorPreferenceData.get(source.getServer());
				if (LocatorVisibilityService.isHidden(player, data)) {
					source.sendSuccess(() -> sentence("You are currently ", "hidden", ChatFormatting.YELLOW, " from the player locator bar."), false);
				} else {
					source.sendSuccess(() -> sentence("You are currently ", "visible", ChatFormatting.GREEN, " on the player locator bar."), false);
				}
			}
		}
		return 1;
	}

	private static int showTarget(CommandContext<CommandSourceStack> context) {
		return runTarget(context, Operation.SHOW);
	}

	private static int hideTarget(CommandContext<CommandSourceStack> context) {
		return runTarget(context, Operation.HIDE);
	}

	private static int statusTarget(CommandContext<CommandSourceStack> context) {
		return runTarget(context, Operation.STATUS);
	}

	private static int runTarget(CommandContext<CommandSourceStack> context, Operation operation) {
		CommandSourceStack source = context.getSource();

		if (!LocatorVisibilityService.isLocatorBarEnabled(source.getServer())) {
			source.sendFailure(LOCATOR_BAR_DISABLED);
			return 0;
		}

		String input = StringArgument.getString(context, TARGET_ARGUMENT);
		Optional<ResolvedPlayer> target = LocatorVisibilityService.resolveTarget(source.getServer(), input);
		if (target.isEmpty()) {
			source.sendFailure(UNKNOWN_PLAYER);
			return 0;
		}

		ResolvedPlayer resolved = target.get();
		String name = displayName(resolved);

		switch (operation) {
			case SHOW -> {
				VisibilityResult result = LocatorVisibilityService.showPlayer(source.getServer(), resolved.uuid(), resolved.name());
				if (result == VisibilityResult.CHANGED) {
					source.sendSuccess(() -> Component.literal(name + " is now visible on the player locator bar.").withStyle(ChatFormatting.GREEN), false);
				} else {
					source.sendSuccess(() -> sentence(name + " is already ", "visible", ChatFormatting.GREEN, " on the player locator bar."), false);
				}
			}
			case HIDE -> {
				VisibilityResult result = LocatorVisibilityService.hidePlayer(source.getServer(), resolved.uuid(), resolved.name());
				if (result == VisibilityResult.CHANGED) {
					source.sendSuccess(() -> Component.literal(name + " is now hidden from the player locator bar.").withStyle(ChatFormatting.YELLOW), false);
				} else {
					source.sendSuccess(() -> sentence(name + " is already ", "hidden", ChatFormatting.YELLOW, " from the player locator bar."), false);
				}
			}
			case STATUS -> {
				if (LocatorVisibilityService.isHidden(resolved.uuid(), dataFor(source))) {
					source.sendSuccess(() -> sentence(name + " is currently ", "hidden", ChatFormatting.YELLOW, " from the player locator bar."), false);
				} else {
					source.sendSuccess(() -> sentence(name + " is currently ", "visible", ChatFormatting.GREEN, " on the player locator bar."), false);
				}
			}
		}
		return 1;
	}

	private static LocatorPreferenceData dataFor(CommandSourceStack source) {
		return LocatorPreferenceData.get(source.getServer());
	}

	private static String displayName(ResolvedPlayer resolved) {
		String name = resolved.name();
		if (name == null || name.isBlank()) {
			return resolved.uuid().toString();
		}
		return name;
	}

	private static Component sentence(String before, String word, ChatFormatting color, String after) {
		return Component.literal(before).withStyle(ChatFormatting.GRAY)
			.append(Component.literal(word).withStyle(color))
			.append(Component.literal(after).withStyle(ChatFormatting.GRAY));
	}

	private enum Operation {
		SHOW,
		HIDE,
		STATUS
	}
}
