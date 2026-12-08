# Don't Locate Me! — Complete Specification & Implementation Reference

> This document is the single source of truth for **what this mod is supposed to do** and **how it works**. It describes the exact behavior, the vanilla mechanics it relies on, the data model, every decision path, and every invariant that must never be broken. Read it fully before changing any code.

## 1. Overview

**Don't Locate Me!** is a server-side Fabric mod for **Minecraft Java Edition 26.4** (mod id `dontlocateme`, version `26.4`, author `DUzzL`, license MIT). It lets players hide themselves from the vanilla **player locator bar**, and lets operators do the same for any other player — online or offline, by name or UUID.

**What it changes (exactly):** for each hidden player, exactly one thing — the **base value** of the vanilla `WAYPOINT_TRANSMIT_RANGE` attribute is set to `0`. Everything else the mod touches (permissions, gamerules, ops/whitelist, other players, other attributes) is only ever **read**, never modified.

**What it does NOT do:** no client code, no packets, no HUD, no keybinds, no mixins, no access wideners, no reflection on private fields, no tick loop, no config file or config library, no analytics, no update checks. It ships exactly one command, one permission node, one SavedData file, and three lifecycle event listeners.

**Client compatibility:** clients never need this mod. Every command argument uses a vanilla-serialized type, every message is a literal text `Component`, and all state lives on the server.

### Design principles (invariant, non-negotiable)

1. **Never touch a player with no preference.** A player with no saved record is visible and joins with zero attribute modifications.
2. **Never break the game.** No lifecycle handler may ever throw (all are error-contained). No invalid value may ever be written. Corrupt stored data is repaired with a fallback, never fatal.
3. **Only do what was designed.** The mod modifies exactly one attribute base value and one SavedData file. It never writes to ops, whitelist, permission sets, gamerules, scoreboards, tags, advancements, or datapacks.
4. **Server-only but universal.** `environment: "*"` so it also works inside the integrated server in singleplayer, but all functionality runs on the logical server; there is no client-side logic.

---

## 2. Project snapshot

- Minecraft **26.4** — **unobfuscated**: no Yarn, no `mappings` declaration, plain `net.minecraft.*` names everywhere.
- Fabric Loader **0.20.1**, Fabric Loom **1.19.7**, Fabric API **0.169.2+26.4**.
- Java toolchain **25** (`--release 25` on all `JavaCompile` tasks; source/target compatibility 25).
- Package: `dev.duzzl.dontlocateme`. Output JAR: `build/libs/dont-locate-me-26.4.jar`.

### File structure

```
src/main/java/dev/duzzl/dontlocateme/
├── DontLocateMe.java                  ModInitializer: command registration + 3 lifecycle events
├── command/
│   └── DontLocateCommand.java         Brigadier tree, message catalog, permission/gamerule checks
├── permission/
│   └── ModPermissions.java            Permission node dontlocateme.use + operator bypass
├── service/
│   └── LocatorVisibilityService.java  ALL visibility logic (shared by commands + events)
└── data/
    ├── LocatorPreferenceData.java     Server-wide SavedData (Overworld storage), codecs
    └── PlayerLocatorPreference.java   Per-player preference record + codec
src/main/resources/
└── fabric.mod.json
```

### `fabric.mod.json` (exact)

- `id`: `dontlocateme` — `version`: `${version}` (expanded to `26.4` by `processResources`) — `name`: `Don't Locate Me!`
- `description`: `Lets players hide themselves from the vanilla player locator bar.`
- `authors`: `DUzzL` — `license`: `MIT` — `environment`: `"*"` (universal).
- `entrypoints`: only `main` → `dev.duzzl.dontlocateme.DontLocateMe`. **No client entrypoint.**
- `depends`: `fabricloader >= 0.20.1`, `minecraft ~26.4`, `java >= 25`, `fabric-api *`.

---

## 3. The vanilla mechanic the mod relies on

The player locator bar lists "waypoint transmitters" (players). Whether a transmitter is shown to a receiver is decided by `WaypointTransmitter.doesSourceIgnoreReceiver(source, receiver)`:

```
range   = min(source.getAttributeValue(WAYPOINT_TRANSMIT_RANGE),
              receiver.getAttributeValue(WAYPOINT_RECEIVE_RANGE))
ignored = (spectator / riding conditions)
          OR distance(source, receiver) >= range
```

Consequences that make the mod work:

- A source with an **effective transmit range of 0** is always ignored (a distance can never be `< 0`), so it never appears on anyone's locator bar. Setting the base value of `WAYPOINT_TRANSMIT_RANGE` to `0` is precisely how this mod hides a player.
- The attribute is evaluated with `getAttributeValue` (base value **+ modifiers**). The mod controls only the **base value**. Vanilla players carry no default modifiers on this attribute, so base `0` → effective `0`.
- The mod only ever touches `WAYPOINT_TRANSMIT_RANGE`. It never touches `WAYPOINT_RECEIVE_RANGE`, so a hidden player still sees everyone else — only their own transmission is suppressed.
- The vanilla default base value for `WAYPOINT_TRANSMIT_RANGE` is exactly `60000000.0` (`6.0E7`). The mod uses this same constant (`DEFAULT_TRANSMIT_RANGE`) as its fallback/restore default, so "restore to default" is indistinguishable from "restore to vanilla".

---

## 4. Commands — complete specification

### 4.1 Command tree

```
dontlocate
├── (no subcommand)                 → gray usage message
├── show
│   ├── (no argument)               → self variant
│   └── <player>   [operator only]  → target variant
├── hide
│   ├── (no argument)               → self variant
│   └── <player>   [operator only]  → target variant
└── status
    ├── (no argument)               → self variant
    └── <player>   [operator only]  → target variant
```

- The root `dontlocate` has **no permission predicate** (a root predicate would replace the mod's custom error with a generic unknown-command response).
- The `<player>` argument node is gated by `requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))` — a vanilla operator (level 2+) check. It is invisible to non-operators, always works for operators regardless of permission plugins, and works from the server console.
- The `<player>` argument type is **`net.minecraft.commands.arguments.StringArgument.word()`** (26.4+: `Commands.argument` only accepts vanilla `SerializableArgument` types; Brigadier's own `StringArgumentType` throws "Invalid argument type") — a built-in, registry-serialized type that every client already knows. It parses a single non-whitespace token. Tab-completion is attached with `.suggests(SuggestionProviders.serverOnly(...))` (26.4+: plain Brigadier `SuggestionProvider` lambdas are rejected with "Invalid suggestion type") delegating to `LocatorVisibilityService.suggestTargets`.
- No aliases, no toggle command.

### 4.2 Self variants (`/dontlocate show|hide|status`) — exact order

Each self invocation runs these checks **in this exact order**; the first failure stops execution and returns `0`:

1. **Player check.** If the source is not a `ServerPlayer` (console, command block, ...) → red `This command can only be used by a player.`, return `0`.
2. **Permission check.** `ModPermissions.canUseSelfCommands(source)`:
   - `true` if the source's permission set contains `Permissions.COMMANDS_GAMEMASTER` (operator bypass, always wins);
   - otherwise `source.checkPermission(USE, true)` — the `dontlocateme.use` node with default `true`.
   - On denial → red `You do not have permission to use this command.`, return `0`.
3. **Gamerule check.** `LocatorVisibilityService.isLocatorBarEnabled(server)` reads `GameRules.LOCATOR_BAR`. If disabled → red `The player locator bar is disabled globally on this server.`, return `0`, **no state change**.
4. **Execute** the operation against the calling player (UUID + current name):

| operation | action | CHANGED message | already-message |
|---|---|---|---|
| `show` | `showPlayer(server, uuid, name)` | green `You are now visible on the player locator bar.` | gray + green `You are already visible on the player locator bar.` |
| `hide` | `hidePlayer(server, uuid, name)` | yellow `You are now hidden from the player locator bar.` | gray + yellow `You are already hidden from the player locator bar.` |
| `status` | `isHidden(player, data)` | — | gray + yellow `You are currently hidden from the player locator bar.` / gray + green `You are currently visible on the player locator bar.` |

Returns `1` on success.

### 4.3 Target variants (`/dontlocate show|hide|status <player>`) — exact order

1. **Gamerule check** first — same red error, return `0`, no state change.
2. Read the raw token via `StringArgument.getString(context, "player")`.
3. **Resolve** via `resolveTarget(server, input)`. If unresolved → red `Could not find a known player with that name or UUID.`, return `0`.
4. Compute the **display name** (`displayName`): the best known name, or the UUID string if the name is unknown/blank.
5. **Execute** the operation against the resolved UUID (passing the resolved name as the "cached name"):

| operation | action | CHANGED message | already-message |
|---|---|---|---|
| `show` | `showPlayer(server, uuid, name)` | green `<Name> is now visible on the player locator bar.` | gray + green `<Name> is already visible on the player locator bar.` |
| `hide` | `hidePlayer(server, uuid, name)` | yellow `<Name> is now hidden from the player locator bar.` | gray + yellow `<Name> is already hidden from the player locator bar.` |
| `status` | `isHidden(uuid, data)` | — | gray + yellow `<Name> is currently hidden from the player locator bar.` / gray + green `<Name> is currently visible on the player locator bar.` |

- The result is sent **only to the command source**. The target player is never messaged.
- Returns `1` on success.

### 4.4 Message catalog (exact)

All messages are literal `Component`s built with `Component.literal(...)`. No translation keys. ASCII only (no em dashes, no emojis).

| color | message |
|---|---|
| gray | `Usage: /dontlocate <show|hide|status> [player]` |
| red | `This command can only be used by a player.` |
| red | `You do not have permission to use this command.` |
| red | `The player locator bar is disabled globally on this server.` |
| red | `Could not find a known player with that name or UUID.` |
| green | `You are now visible on the player locator bar.` |
| yellow | `You are now hidden from the player locator bar.` |
| gray + green | `You are already visible on the player locator bar.` |
| gray + yellow | `You are already hidden from the player locator bar.` |
| gray + yellow | `You are currently hidden from the player locator bar.` |
| gray + green | `You are currently visible on the player locator bar.` |
| green | `<Name> is now visible on the player locator bar.` |
| yellow | `<Name> is now hidden from the player locator bar.` |
| gray + green | `<Name> is already visible on the player locator bar.` |
| gray + yellow | `<Name> is already hidden from the player locator bar.` |
| gray + yellow | `<Name> is currently hidden from the player locator bar.` |
| gray + green | `<Name> is currently visible on the player locator bar.` |

The "sentence" messages are produced by `sentence(before, word, color, after)`:

```
Component.literal(before).withStyle(GRAY)
    .append(Component.literal(word).withStyle(color))
    .append(Component.literal(after).withStyle(GRAY))
```

Brigadier return values: success → `1`; denied / invalid / disabled → `0`.

---

## 5. The state model

### 5.1 `PlayerLocatorPreference` (data/PlayerLocatorPreference.java)

An immutable record:

```
record PlayerLocatorPreference(
    boolean hidden,
    double  restoreTransmitRange,
    boolean pendingRestore,
    @Nullable String lastKnownName
)
```

- `hidden` — the player wants to be invisible.
- `restoreTransmitRange` — the base value to restore when shown again. Never `0`, never non-finite (enforced on write and on restore).
- `pendingRestore` — the restore has been staged for a currently-offline player and must be applied on the next join.
- `lastKnownName` — the most recent known in-game name, used to resolve and display offline targets.

**Codec** (what gets serialized into the SavedData file):

| field | codec | notes |
|---|---|---|
| `hidden` | `Codec.BOOL.fieldOf("hidden")` | required |
| `restoreTransmitRange` | `Codec.DOUBLE.fieldOf("restoreTransmitRange")` | required |
| `pendingRestore` | `Codec.BOOL.fieldOf("pendingRestore")` | required |
| `lastKnownName` | `Codec.STRING.optionalFieldOf("lastKnownName")` | absent → `null` (backward compatible) |

**Factories:**
- `hidden(restore, name)` → `(true, restore, false, name)`
- `pendingRestore(restore, name)` → `(false, restore, true, name)`

### 5.2 The three logical states

A player is always in exactly one of three states:

| state | record | meaning |
|---|---|---|
| **visible** | no record | appears on the locator bar; nothing stored, nothing changed on join |
| **hidden** | `hidden=true, pendingRestore=false` | transmit range forced to `0` |
| **pending restore** | `hidden=false, pendingRestore=true` | an operator "showed" an offline player; the saved range must be applied on the next join, then the record is deleted |

A record where both flags are `false` is treated as *visible* by all logic and is removed whenever encountered.

### 5.3 Where the state lives (LocatorPreferenceData)

`LocatorPreferenceData extends SavedData` — a single global map for the whole server, stored in the **Overworld's** data storage (`server.overworld().getDataStorage()`), so it applies to every dimension and survives restarts.

```
SavedDataType<TYPE>:
  id           = Identifier.fromNamespaceAndPath("dontlocateme", "preferences")
  constructor  = () -> new LocatorPreferenceData()
  codec        = RecordCodecBuilder {
                    preferences: Codec.unboundedMap(Codec.STRING, PlayerLocatorPreference.CODEC)
                 }
  fixTypes     = DataFixTypes.SAVED_DATA_GAME_RULES
```

- Keys are UUID strings; values are `PlayerLocatorPreference` records.
- On load, any key that is not a valid UUID is **skipped** (it never fails the whole load).
- File on disk: `world/data/dontlocateme/preferences.dat` (Overworld data folder).
- Access: `LocatorPreferenceData.get(server)` → `server.overworld().getDataStorage().computeIfAbsent(TYPE)`.

### 5.4 Dirty tracking (`setDirty()`)

- `put(uuid, pref)`: writes the map entry, then calls `setDirty()` **only if** `!pref.equals(previous)` — i.e. only on an actual change. Re-writing an identical record does not mark dirty.
- `remove(uuid)`: removes the entry and calls `setDirty()` only if an entry was actually removed.
- The mod never writes custom JSON, never uses scoreboards/tags/advancements/datapacks, and never stores anything keyed by username (only by UUID).

### 5.5 Corruption handling

- `restoreValue(pref)` validates the stored `restoreTransmitRange`; usable iff `Double.isFinite(v) && v > 0.0`. Otherwise it logs **one** `LOGGER.warn("Stored restore transmit range {} is invalid, falling back to {}", ...)` and returns `DEFAULT_TRANSMIT_RANGE` (`60000000.0`). Never crashes.
- `SavedDataStorage.computeIfAbsent` is itself exception-safe: a failed load logs an error and falls back to a fresh (empty) instance.

---

## 6. Core operations — step by step

All mutations happen on the server thread. `LocatorVisibilityService` is a final utility class with a private constructor.

Constants: `DEFAULT_TRANSMIT_RANGE = 60000000.0D`, `TRANSMIT_RANGE = Attributes.WAYPOINT_TRANSMIT_RANGE` (`Holder<Attribute>`).

### 6.1 `applyPreference(player, data)` — used by the lifecycle events

1. `preference = data.get(uuid)`; if `null` → **return, touch nothing** (visible players are never modified).
2. `attribute = transmitRange(player)` (`player.getAttribute(TRANSMIT_RANGE)`); if `null` → **return and leave the record untouched** so it is retried on a later join instead of dropping state.
3. If `hidden`:
   - if `attribute.getBaseValue() != 0.0` → `attribute.setBaseValue(0.0)` (no-op when already 0);
   - `data.put(uuid, hidden(preference.restoreTransmitRange(), name))` — refreshes the stored name (marks dirty only if something changed).
4. Else if `pendingRestore`:
   - `attribute.setBaseValue(restoreValue(preference))` (validated fallback to `60000000.0`);
   - `data.remove(uuid)` — the staged restore is now applied, the record is gone.

### 6.2 `hidePlayer(server, uuid, cachedName)` — dispatcher

Loads the data; if a player with that UUID is **online** → `hideOnline(online, data)`; otherwise → `hideOffline(data, uuid, cachedName)`.

### 6.3 `hideOnline(player, data)` — hide a player right now

1. `restore = DEFAULT_TRANSMIT_RANGE`.
2. If an existing record has a usable `restoreTransmitRange` → `restore = existing.restoreTransmitRange()` (preserve it — **never overwrite a stored restore with `0`**).
3. Else if the attribute exists and its current base value is usable → `restore = attribute.getBaseValue()` (capture the player's actual custom range).
4. `wasHidden = existing != null && existing.hidden()`.
5. If the attribute exists → `attribute.setBaseValue(0.0)` (hides immediately).
6. `data.put(uuid, hidden(restore, name))`.
7. Return `wasHidden ? UNCHANGED : CHANGED` (a repeated hide on an already-hidden player reports "already hidden").

### 6.4 `hideOffline(data, uuid, cachedName)` — hide an offline player

1. `wasHidden = existing != null && existing.hidden()`.
2. `restore` = existing usable restore, else `DEFAULT_TRANSMIT_RANGE`.
3. `name = resolveName(cachedName, existing)` (cached name wins, else the stored last-known name, else `null`).
4. `data.put(uuid, hidden(restore, name))`.
5. Return `wasHidden ? UNCHANGED : CHANGED`. On the player's next join, `applyPreference` sets the range to `0`.

### 6.5 `showPlayer(server, uuid, cachedName)` — dispatcher

Online → `showOnline(online, data)`; offline → `showOffline(data, uuid, cachedName)`.

### 6.6 `showOnline(player, data)` — show a player right now

1. If an existing record is `hidden` **or** `pendingRestore`:
   - if the attribute exists → `attribute.setBaseValue(restoreValue(existing))` (the exact previous range comes back);
   - `data.remove(uuid)`;
   - return `CHANGED`.
2. Else if a (non-hidden) record exists → `data.remove(uuid)`.
3. If there is no hidden record but the base value is not usable (`<= 0`, non-finite, or the attribute is missing):
   - if the attribute exists → `attribute.setBaseValue(DEFAULT_TRANSMIT_RANGE)`; return `CHANGED`. This makes `/dontlocate show` meaningful even when the state was lost.
4. Otherwise (already visible, usable range) → return `UNCHANGED` ("already visible"); the attribute is **not** touched.

### 6.7 `showOffline(data, uuid, cachedName)` — show an offline player

1. If there is no record, or the record is **not** `hidden` (i.e. already visible or already pending) → return `UNCHANGED` (the command reports "already visible").
2. Otherwise: `restore = restoreValue(existing)`; `name = resolveName(cachedName, existing)`; `data.put(uuid, pendingRestore(restore, name))`; return `CHANGED`.
3. The record is **not deleted immediately** — it becomes `pendingRestore` so the range is applied on the next join (`applyPreference`), because the offline player's saved entity data may still contain a range of `0`.

### 6.8 `restoreValue(pref)` / `isUsableRestore(v)`

- `isUsableRestore(v)` ⇔ `Double.isFinite(v) && v > 0.0`.
- `restoreValue(pref)`: returns the stored value if usable, otherwise logs one warning and returns `DEFAULT_TRANSMIT_RANGE`.

### 6.9 `VisibilityResult`

`CHANGED` → the "now visible/hidden" message; `UNCHANGED` → the "already visible/hidden" message. It only describes whether the command had an effect, and is derived from the stored records (never from the attribute, never by comparing messages).

---

## 7. Lifecycle (no tick loop — Fabric events only)

Registered in `DontLocateMe.onInitialize()`:

1. `CommandRegistrationCallback.EVENT.register(DontLocateCommand::register)`
2. `ServerPlayerEvents.JOIN.register(LocatorVisibilityService::safeApplyPreference)`
3. `ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> safeApplyPreference(newPlayer))`
4. `ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> safeApplyPreference(player))`
5. One log line: `Don't Locate Me! initialized`

### `safeApplyPreference(player)` — the error container

```
try {
    server = serverOf(player);            // player.level().getServer()
    if (server == null) return;
    applyPreference(player, LocatorPreferenceData.get(server));
} catch (Exception e) {
    LOGGER.warn("Could not apply locator preference for {}: {}", name, e.toString());
}
```

This guarantees the mod can never abort a join, respawn, or dimension change. **Fabric events do not catch listener exceptions** — an uncaught throw would propagate into vanilla `placeNewPlayer`/`respawn` and kick the player (this is a real, previously-fixed failure mode; see §13).

Behavior per event:

- **JOIN:** hidden → range forced to `0`; pendingRestore → range restored and record removed; no record → nothing. No join message is sent.
- **AFTER_RESPAWN:** re-applies to the **new** entity so death/respawn cannot lose the hidden state. (Vanilla's `ServerPlayer.restoreFrom` also copies base attribute values via `assignBaseValues`, but the event is the authoritative re-apply.)
- **AFTER_PLAYER_CHANGE_LEVEL:** re-applies so a hidden player stays at `0` across dimensions. Visible players are not touched.

---

## 8. Target resolution & suggestions

### `resolveTarget(server, input)` — exact order (never performs a blocking profile lookup)

1. **UUID:** if `input` parses as a `UUID` → `ResolvedPlayer(uuid, bestName(server, uuid))`.
2. **Online name:** `playerList.getPlayerByName(input)` (exact match) → `ResolvedPlayer(uuid, onlineName)`.
3. **Cached preference name:** iterate `data.preferences()`; if `input.equals(pref.lastKnownName())` → `ResolvedPlayer(entryKey, input)`.
4. **Ops list:** `findByName(playerList.getOps().getEntries(), input)`.
5. **Whitelist:** `findByName(playerList.getWhiteList().getEntries(), input)`.
6. Otherwise → `Optional.empty()` (→ the red unknown-player error).

### `bestName(server, uuid)` — the best known display/resolution name

1. Online player with that UUID → their current name.
2. Saved preference `lastKnownName`.
3. Ops entry by UUID (`findById`).
4. Whitelist entry by UUID (`findById`).
5. Else the UUID string itself.

### `displayName(resolved)`

`resolved.name()` if non-null and non-blank, otherwise the UUID string.

### `suggestTargets(server, builder)` — tab completion

A `TreeSet` (natural order, deduplicated) containing:
1. every online player's name,
2. every stored preference's `lastKnownName`,
3. every ops name,
4. every whitelist name.

Each name is offered with `builder.suggest(name)`. Only reachable by operators (the `<player>` node is operator-gated).

### Name lookup helpers

`findByName` / `findById` iterate `Collection<? extends StoredUserEntry<NameAndId>>` (the ops/whitelist entries), reading `entry.getUser()` (a `NameAndId` record with `id()` and `name()`); entries with a null user are skipped.

---

## 9. Permissions

### The node

`ModPermissions.USE = PermissionNode.of(Identifier.fromNamespaceAndPath("dontlocateme", "use"))` — a boolean node, **default `true`**. Fabric Permission API v1 provides the LuckPerms bridge, so in LuckPerms it appears as `dontlocateme.use`. No `me.lucko.fabric.api.permissions.v0`, no LuckPerms dependency, no reflection.

### `canUseSelfCommands(source)`

1. `source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)` → `true` (operator bypass, always wins);
2. otherwise `source.checkPermission(USE, true)` — `true` when nothing sets the node, `false` when explicitly denied (e.g. by LuckPerms).

### Rules

- **Self variants:** require `dontlocateme.use`; operators bypass any denial.
- **Target variants:** gated only by the vanilla operator predicate on the `<player>` node — never by `dontlocateme.use`; they also work from the console.
- **No permission predicate on the root** `/dontlocate` (it would replace the custom error with an unknown-command response).
- Permission affects command usage only. An already-hidden player stays hidden even if the permission is later denied (denial never reverts state).
- **Gamerule `locatorBar`** (read-only): when off, every variant returns the red gamerule error with no state change; when re-enabled, personal preferences are intact.

---

## 10. Defensive guarantees & what the mod never does

**Guarantees (invariants that must never be broken):**

1. No lifecycle handler throws (everything goes through `safeApplyPreference`).
2. `transmitRange(player)` is always null-checked before use.
3. Only `0.0` or a validated finite `> 0` double is ever written as an attribute base value.
4. A stored restore value is never overwritten with `0` (repeated `hide` preserves it).
5. `setDirty()` is only called when the map actually changed.
6. Invalid stored data falls back safely with at most one warning.
7. The respawn event applies to the NEW player entity, never the old one.

**The mod NEVER (these are read-only or untouched):**

- writes to ops, whitelist, permission sets, or gamerules;
- modifies `WAYPOINT_RECEIVE_RANGE` or any other attribute;
- writes to player NBT directly (no `CompoundTag`, `getPersistentData`, `save`, etc. — the only player-data change is the vanilla-persisted attribute base value);
- uses custom `ArgumentType`s, mixins, access wideners, packets, tick loops, config files, or any client code.

---

## 11. Edge cases (must keep working)

1. New player visible by default; joining does not modify attributes.
2. `hide` makes the player non-transmitting immediately.
3. Repeated `hide` never overwrites the restore value with `0`.
4. Hidden player reconnects → still hidden.
5. Hidden player respawns → still hidden (applied to the new entity).
6. Hidden player changes dimension → still hidden.
7. Hidden player runs `show` → the exact previous range is restored.
8. Server restart preserves hidden states and restore values (SavedData).
9. Operator hides an offline player → hidden on next join.
10. Operator shows an offline hidden player → previous range restored on next join (pendingRestore).
11. LuckPerms denial of `dontlocateme.use` → custom red permission error.
12. No permission config → all three self commands work (default `true`).
13. Operators bypass LuckPerms denial on all commands.
14. Denied-but-already-hidden player stays hidden.
15. Non-operators cannot see or use the target variants.
16. Console can use target variants (by name or UUID).
17. Console gets the player-only error on self variants.
18. `locatorBar` off → all variants return the red gamerule error; preferences unchanged.
19. Gamerule re-enabled → previous preferences intact.
20. Invalid names/UUIDs → clean red unknown-player error.
21. Corrupted stored restore value → safe fallback to `60000000.0` (one warning, no crash).
22. Corrupt preferences file → `computeIfAbsent` falls back to empty data (no crash).
23. Missing waypoint attribute on an entity → preference skipped, record kept, retried later (no NPE).
24. Loads on a dedicated server with no client mod; no client class access.
25. Works against the integrated logical server in singleplayer (environment stays universal).
26. Operators can join and use the target variants (the `<player>` node uses a built-in serializable argument type).
27. `./gradlew build` succeeds on Java 25.

---

## 12. Hard constraints (must never violate)

- No Yarn / mappings / intermediary names; keep the unobfuscated build untouched except for deliberate changes.
- No client imports (`net.minecraft.client.*`, `net.fabricmc.fabric.api.client.*`), no client entrypoint, no mixins, no access wideners, no reflection on private fields, no custom packets, no custom HUD, no keybinds, no config file/library, no analytics, no update checks.
- All state mutation on the server thread; no per-tick polling; Fabric events only.
- Never execute command strings internally; use Java APIs for attributes, gamerules, players, and saved data.
- No custom Brigadier `ArgumentType` classes (see §13). Use built-in serializable types only.
- No XaprosMP references anywhere; no example/template code, identifiers, or assets.
- At most one concise init log message; no stack traces for normal command mistakes; at most one warning for corrupt data.
- All feedback via literal `Component`s (clients must not need the mod); no translation keys; ASCII only.
- `environment` stays `"*"`; only a `main` entrypoint.
- Never put a permission predicate on the `/dontlocate` root.

---

## 13. Known gotchas / root causes already fixed

1. **Custom `ArgumentType` breaks operator joins (critical).** `PlayerTargetArgument` — a custom, unregistered `ArgumentType` — was removed. When the server serializes the command tree (`ClientboundCommandsPacket` → `ArgumentTypeInfos.byClass`), every node visible to a player must have a registered type. Because the `<player>` node was operator-gated, it only appeared in OPs' trees, so **only OPs were kicked with "Invalid player data" on join** (stack trace: `Commands.sendCommands` → `PlayerList.sendPlayerPermissionLevel` → `placeNewPlayer`). Deoping allowed the join; re-opping kicked again. **Fix:** built-in `StringArgument.word()` + `.suggests(...)`. Never reintroduce a custom argument type — it also requires the client to have the mod.
2. **`AFTER_RESPAWN` argument order.** The callback is `afterRespawn(OLD player, NEW player, boolean alive)`. Applying to the old (discarded) entity silently breaks re-application; always use the second argument (the new player).
3. **`GameProfile.name()` vs `getName()`.** In 26.4 the accessor is `name()`; `getName()` does not compile.
4. **Fabric events do not catch exceptions.** Any listener throw propagates into vanilla login/respawn code and can kick players. All listeners must be error-contained (`safeApplyPreference`).
5. **`ServerPlayer.level()` already returns `ServerLevel`** — no cast needed in `serverOf`.

---

## 14. File-by-file reference

### `DontLocateMe.java`
`ModInitializer`. Constants `MOD_ID = "dontlocateme"` and `LOGGER`. `onInitialize()` registers the command callback and the three lifecycle events (all funneled through `safeApplyPreference`), then logs one line.

### `command/DontLocateCommand.java`
Static utility (private constructor). Builds the `dontlocate` tree; `selfAndAdminNode(name, selfCmd, adminCmd)` adds each subcommand with a self executor and an operator-gated `<player>` node (`StringArgument.word()` + `.suggests(...)` + `requires(hasPermission(Require(COMMANDS_GAMEMASTER)))`). `runSelf` / `runTarget` implement the exact check order and message selection, driven by the `Operation` enum (`SHOW`/`HIDE`/`STATUS`). `sentence(...)` builds gray+colored-word messages. All messages are `static final Component`s.

### `permission/ModPermissions.java`
`USE = PermissionNode.of(Identifier.fromNamespaceAndPath("dontlocateme", "use"))`. `canUseSelfCommands(source)`: operator bypass, else `source.checkPermission(USE, true)`.

### `service/LocatorVisibilityService.java`
All visibility logic (see §6–§8). Public: `DEFAULT_TRANSMIT_RANGE`, `TRANSMIT_RANGE`, `serverOf`, `isLocatorBarEnabled`, `applyPreference`, `safeApplyPreference`, `hidePlayer`, `showPlayer`, `isHidden` (overloaded for `ServerPlayer` and `UUID`), `resolveTarget`, `suggestTargets`. Private helpers: `hideOnline`, `hideOffline`, `showOnline`, `showOffline`, `restoreValue`, `isUsableRestore`, `transmitRange` (nullable), `resolveName`, `bestName`, `findByName`, `findById`, `addKnownNames`, `parseUuid`. Nested types: `VisibilityResult {CHANGED, UNCHANGED}` and `ResolvedPlayer(UUID uuid, String name)`.

### `data/LocatorPreferenceData.java`
`SavedData` subclass (see §5). `TYPE` (`SavedDataType`, id `dontlocateme:preferences`, `DataFixTypes.SAVED_DATA_GAME_RULES`). `get(server)` → `server.overworld().getDataStorage().computeIfAbsent(TYPE)`. Methods: `preferences()`, `get(uuid)`, `put(uuid, pref)` (dirty only on change), `remove(uuid)` (dirty only if removed). The map codec parses UUID keys and skips invalid ones.

### `data/PlayerLocatorPreference.java`
Record + codec + factories (see §5.1).

---

## 15. Build & verification

```
export JAVA_HOME=/Library/Java/JavaVirtualMachines/openjdk-25.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew clean build
```

Verify:
1. Build succeeds on Java 25 with no errors or warnings.
2. `build/libs/dont-locate-me-26.4.jar` exists and contains `fabric.mod.json` (version expanded to `26.4`), all `dev/duzzl/dontlocateme/**` classes, and `LICENSE_dont-locate-me`.
3. No `mappings`/Yarn anywhere; no `net.minecraft.client.*` or Fabric client API imports; no custom `ArgumentType`; no XaprosMP/example identifiers.
4. `fabric.mod.json` matches §2 exactly.
5. On a live server: non-OP joins, OP joins, `/dontlocate` works for both, offline show/hide works, and operators are never kicked.
