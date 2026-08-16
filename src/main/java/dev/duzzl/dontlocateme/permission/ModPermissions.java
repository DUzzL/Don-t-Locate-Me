package dev.duzzl.dontlocateme.permission;

import net.fabricmc.fabric.api.permission.v1.PermissionNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.resources.Identifier;
import net.minecraft.server.permissions.Permissions;

public final class ModPermissions {
	/**
	 * Controls the three self commands. Exposed to LuckPerms as {@code dontlocateme.use}.
	 * Defaults to allowed; operators always bypass an explicit denial.
	 */
	public static final PermissionNode<Boolean> USE = PermissionNode.of(Identifier.fromNamespaceAndPath("dontlocateme", "use"));

	private ModPermissions() {
	}

	public static boolean canUseSelfCommands(CommandSourceStack source) {
		if (source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
			return true;
		}
		return source.checkPermission(USE, true);
	}
}
