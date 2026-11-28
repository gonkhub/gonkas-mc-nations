# omnifix

Compatibility patches for the gonk server pack. Three mixins and one registry addition, no Gradle.

**Building:** `sh build.sh` from Git Bash produces `build/libs/omnifix-<version>.jar`. No Gradle:
it compiles straight against the jars in the nations instance's `mods/` folder. Paths are
overridable from the environment (`PRISM`, `NATIONS_MODS`, `NEOFORGE_JAR`, `MIXINEXTRAS`, `JDK`);
see the top of `build.sh`.

| Patch | Fixes |
|---|---|
| `OmniSpeedControllerBEMixin` | Omni Speed Controller destroying its own shafts on relog |
| `PonderStoryboardGuardMixin` | Hovering an item in JEI crashing the client |
| `TravelersBackpackScreenKeyMixin` | Save and Quit ending in a crash dialog |
| `MinecoloniesMultipleColoniesMixin` | A second colony asking you to abandon the first |
| `CitadelPropertiesBidirectionalMixin` | Spelunkery Table / Cave Codex kicking the player |
| `WindmillAltitudeBonusMixin` | Not a fix: Create windmills turn faster the higher their bearing sits (1.10.0, #34) |

---

# 1. Omni Speed Controller

## The bug

`OmniSpeedControllerBE.getRotationSpeedModifier` computes its gear ratio as:

```java
return hasSource() ? (face != getSourceFacing() ? (float) targetSpeed.value / getSpeed() : 1.0F) : 1.0F;
```

`KineticBlockEntity.getSpeed()` returns `0` whenever the network is overstressed or the tick
rate manager is frozen. `targetSpeed / 0` on a float is `Infinity`.

`RotationPropagator.getConveyedSpeed` then computes:

```java
return from.getTheoreticalSpeed() * rotationSpeedModifier;
```

`getTheoreticalSpeed()` deliberately *ignores* overstress, so it stays non-zero. Non-zero times
Infinity is Infinity, which trips the `tooFast` check in `RotationPropagator.propagateNewSource`
and Create answers with `world.destroyBlock(pos, true)` on the neighbours.

Overstress on its own is harmless, because `getConveyedSpeed` only runs during a propagation
pass — `attachKinetics()` -> `RotationPropagator.handleAdded`, which happens on place, break and
chunk load, not every tick. The two conditions have to coincide. Apokinetics' Kinetic Pylon makes
them coincide reliably: its `KineticBlockEntityMixin` forces a full network recalculation at the
tail of `KineticBlockEntity.initialize()` whenever a pylon's Eterna/Arcana reaches the network,
which flips `overStressed` on mid-chunk-load, exactly while the propagator is walking the network.
That is why the cogwheels attached to an Omni Speed Controller pop on every relog when a pylon is
buffing them.

## The fix

Divide by `getTheoreticalSpeed()` instead of `getSpeed()`. The ratio becomes independent of
overstress, and the conveyed speed works out to `theoretical * (target / theoretical) == target`,
which is what the controller meant. Behaviour is unchanged whenever the network is not
overstressed, because the two speeds are equal there. Zero and non-finite values fall back to a
ratio of `1.0F`.

This is a fix for the DnDesires side only. Apokinetics recalculating the network inside
`initialize()` is a separate defect and is not addressed here.

---

# 2. Ponder storyboards can crash the client from a tooltip

## The bug

`PonderSceneRegistry.compileScene` hands a fresh `SceneBuilder` to whatever storyboard an addon
registered, and nothing between that call and `ItemStack.getTooltipLines` catches anything:

```
onItemTooltip -> PonderTooltipHandler.addToTooltip -> deferredTick -> PonderUI.of
  -> PonderSceneRegistry.compile -> compileScene -> someAddon::itsScene   *boom*
```

That path starts at a mouse-over. Opening JEI and dragging the cursor across the item grid is
enough to reach it, so any addon whose storyboard touches an API that moved is a crash on cursor
movement rather than a broken ponder page.

The live example is Create: Enchantment Industry `2.5.0-preview-alpha1`. Its
`CEIAXPonderScenes.bulkSalvaging` reads `Apoth$Items.RARE_MATERIAL`, which Apotheosis removed in
8.6.0, so it throws `NoSuchFieldError` every time that scene compiles. Crash reports from
2026-07-31 and 2026-08-21 are the same stack trace three weeks apart.

## The fix

`@Redirect` the storyboard call and wrap it in a `try`/`catch (Throwable)`. A storyboard that
throws leaves the scene truncated at the point it died and logs once; the client stays up.

This is deliberately generic rather than a patch aimed at CEI. Addons reaching for a host API that
moved is the recurring failure mode in this pack, and none of them should be reachable from a
tooltip. Fixing or pinning the addon is still the real fix — this only stops the failure being
fatal, and the log line names the storyboard class so the actual cause stays findable.

---

# 3. Traveler's Backpack crashes on Save and Quit

## The bug

`NeoForgeClientEventHandler.screenTickEvent` is a `ScreenEvent.KeyPressed.Pre` listener. After a
null check on the player, the first thing it does is read
`SERVER.backpackSettings.allowOpeningFromSlot` — a server-spec value, which NeoForge unloads while
tearing the connection down.

Save and Quit runs `PauseScreen.onDisconnect -> Minecraft.disconnect`, which keeps ticking the
client while the level goes away. A key event delivered in that window reaches the listener after
the config is gone and `ModConfigSpec$ConfigValue.get` fails its `checkState`:

```
java.lang.IllegalStateException: Cannot get config value before config is loaded.
```

Nothing is lost — the world is already saved — but the session ends on a crash dialog.

## The fix

`@Inject` at HEAD and cancel when `TravelersBackpackConfig.serverSpec.isLoaded()` is false. The
handler exists to open a backpack from an inventory slot, which is meaningless once the server
config is gone, so skipping it in that window costs nothing.

Upstream: https://github.com/Tiviacz1337/Travelers-Backpack/issues

---

# 4. Cut: the Apokinetics support

Three Kinetic Pylon patches and an "is fully charged" gem attribute filter lived here until
1.3.0. Gonka's MC Nations dropped Apokinetics, so they had nothing left to patch, and one of
them failed loudly on every boot because it aims at a handler Apokinetics merges into Create's
`KineticNetwork`.

The code and the full account are in `cut/apokinetics/`. The gonk pack still runs Apokinetics
with omnifix 1.2.0, where all of it still applies.

---

# 5. MineColonies: more than one colony per player (1.5.0)

MineColonies allows one owned colony per player. Two server handlers enforce it by asking
`IColonyManager.getIColonyByOwner`: `GetColonyInfoMessage` (right-clicking an unclaimed Town
Hall) answers with the "abandon or delete your colony" window, and `CreateColonyMessage`
(confirming the founding) refuses with `create.failed`. The `allowinfinitecolonies` server
config does not lift either; it only makes the abandon route available.

The mixin returns "no owned colony" to those two calls only. Every other caller still sees
the player's first colony. `ColonyManager.createColony` only creates the new colony, sets its
owner and claims its chunks, so the first colony is untouched. Spawn-distance and
colony-distance checks still apply.

---

# 6. Alex's Caves: Spelunkery Table and Cave Codex kick the player (1.6.0)

Alex's Caves keeps Cave Book research in Citadel's per-entity NBT tag and, every time research
is unlocked (a Spelunkery Table translation finishing, a Cave Codex being read), syncs that tag
to the client with Citadel's `citadel:properties` payload. Citadel 2.7.6 registers that payload
`playToServer` only, even though its handler has a clientbound branch. A server-bound-only
payload has no clientbound codec, so the server's encoder throws and the player is disconnected
with `Failed to encode packet 'clientbound/minecraft:custom_payload'`, as is anyone tracking them.

The mixin redirects that one `playToServer` call in `Citadel.registerPayloads` to
`playBidirectional` with the same codec and handler. Must be on both client and server: each
side checks direction against its own registry.

---

# 7. MineColonies Builders use inert cobblestone and inert stone (1.8.0)

thee turns the block a lava+water generator makes into `thee:inert_cobblestone` /
`thee:inert_stone`. Those items have no tags and fit no recipe, which stops AFK generator farms
from being refined into ores. But MineColonies matches a Builder's needs by exact item at every
step, so Builders refused generator cobble for construction too (gonkhub/gonkas-mc-nations#23).

Seven mixins, all on construction-only call sites, let the inert item stand in for the real one:
the hut's request/stock counting, the hut window's "available" column, the Builder's pickup
filter, its "am I holding this block" check, what the hut keeps, the removal on placement, and
the warehouse resolvers. The warehouse ones also check that the hut asking is a structure builder
(`AbstractBuildingStructureBuilder`), because the same code serves the Crusher. A global
"inert = cobblestone" rule would have been one mixin, but the Crusher would then turn inert
cobble into gravel for the Sifter, which is the same farm run by a colony. The reasoning is on
`support/InertConstruction.java`.

The Builder places the blueprint's real block, so a building can be mined back as real
cobblestone. That costs a Builder's time per block plus a player breaking it by hand, so it is
not an AFK farm. Placing the inert block instead would fail Structurize's "already correct"
check and loop. The mixins target javac lambda names from MineColonies 1.1.1420. On another
build they log that they could not apply, and Builders go back to refusing inert cobble.

---

# 8. A NaN contraption collision no longer crashes the server (1.9.0)

`ContinuousOBBCollider.collideMany` pushes an entity out of a contraption along the separating
axis its per-block test recorded in `mf.axis`. The axis is only recorded when a `<` comparison
succeeds, so if any input is NaN (entity box, motion, or the contraption's rotation, which Sable
rewrites into ship space) nothing is recorded and line 153 dereferences null. That is an
"Exception in server tick loop", and it repeats the moment anyone loads the area again. Seen
2026-11-25 on the nations server: two crashes in three minutes, each a second after the same
player logged in next to a contraption they had just built.

`CreateContraptionCollisionGuardMixin` wraps that one call in `ContraptionCollider.collideEntities`.
On the NPE, or on a push-out vector that is not finite (which would otherwise be written into the
entity's position), it returns collideMany's own "not touching" answer, so that entity is not
pushed by that contraption for that tick, and logs one warning a minute. Healthy collisions never
reach either branch. It guards the symptom: the NaN source itself is not identified.

---

## Mixin configs

`omnifix.mixins.json` holds the Omni Speed Controller patch and is `required: true` — DnDesires is
a hard dependency and a silent failure there means popped contraptions.

`omnifix.compat.mixins.json` holds the two client patches and is `required: false` on purpose.
Both target other people's internals, so if Ponder or Traveler's Backpack moves something, the
patch logs that it could not apply and the pack still launches. A defensive patch that bricks
startup when it goes stale is worse than the bug it prevents.

## Building

`sh build.sh` — no Gradle. It compiles against the NeoForge artifact left behind by the
thee-template build, Prism's library folder, and the pack's own Create, DnDesires and
Traveler's Backpack jars. If any of those move or change version, edit the paths at the top
of `build.sh`.

Copy `build/libs/omnifix-<version>.jar` into `minecraft/mods/` and delete the previous version.

---

# Windmill altitude bonus (1.10.0, gonkhub/gonkas-mc-nations#34)

Not a fix: Create windmills get bonus RPM the higher up their bearing is. 1.0x up to `startY`
(63, sea level), a straight line to `maxMultiplier` (2.0) at `fullY` (320), flat above; settings
in the `windmillAltitude` section of `omnifix-common.toml`. Same code as the gonk line's 1.2.1
(branch `gonk`), which is where it was written first.

`WindmillBearingBlockEntity.getGeneratedSpeed()` returns 0 when not running,
`lastGeneratedSpeed` when the contraption entity is not attached yet, and otherwise
`clamp(sails / windmillSailsPerRPM, 1, 16) * direction`. The mixin is a `@ModifyReturnValue`
that only scales the last of those, guarded on the same two fields Create checks:
`lastGeneratedSpeed` is a cached (and NBT-saved) earlier return of this method that already
carries the bonus, so scaling it would compound on every reload. The result is rounded to whole
RPM (goggle readouts are integers) and capped at Create's `maxRotationSpeed`. The arithmetic is
in `support/WindmillAltitude.java`.

# Atlas region danger (1.11.0, gonkhub/gonkas-mc-nations#41)

Atlas regions can carry a danger bonus. Atlas writes it into a newly spawned monster's persistent
data as `atlas:danger` (levels), before Far From Home scales the monster; the band handler adds it
to the level it rolls. Bosses are still capped at `bossMaxLevel`. Without atlas the tag is never
there and nothing changes.

# Level 6 is vanilla; no champions on the starter continent (1.12.0, gonkhub/gonkas-mc-nations#45)

Reported from play: a ~300 hp zombie at a colony about 500 blocks from spawn, and players on the
first ring of continents being two-shot through diamond. Four changes, all in `omnifix-common.toml`:

**Benchmark level.** Far From Home multiplies health by `1 + level * 0.1` and damage by
`1 + level * 0.08`, counted from level 0, so every monster in the world was above stock - even
the level-1 ones at spawn. omnifix now counts from `benchmarkLevel` (6): a level-6 monster has
exactly its stock health and damage, each level below takes a step off (never under
`minMultiplier`, 0.5), each level above adds one. Knockback resistance also starts above the
benchmark. Bosses never go below the benchmark, so a Cataclysm boss near spawn is never weaker
than stock.

**Flatter curve.** Default `levelCurve` is now 1 at spawn, 6 at the starter continent's coast
(4.8k), 8-11 across the first ring of continents (14-30k), then 14 / 18 / 23 / 32 / 50 / 120 at
45k / 60k / 75k / 90k / 120k / 200k. On the first ring that is x1.2-1.5 health and x1.16-1.4
damage, where it used to be x2.1-2.7 and x1.9-2.4.

**Champions.** Thaumaturge champions got a flat +100 max health and x3 damage anywhere, and Mob
Champions' rank (an ADD_MULTIPLIED_BASE modifier) multiplied that +100 too, which is where the 300
hp zombie came from. Now: neither mod rolls on the starter continent (atlas plate (0, 0) and its
waters; a 4.8k radius without atlas), and a champion already there loses its bonuses the next
time it loads. Elsewhere a monster is only ever one kind of champion, and Thaumaturge's two
bonuses come from distance curves (`thaumaturgeHealthBonus`, `thaumaturgeDamageBonus`). Each
monster keeps the bonus it was first given, because Thaumaturge re-applies trait modifiers on
every load. `support/Champions.java` has the detail.

**Rebase.** Monsters that never despawn kept whatever older rules gave them - and the ones saved
before 1.7.0 had been re-scaled on every chunk load (an outpost pillager near spawn was at 5x
health, 3.75x damage). Each scaled monster without the 1.12.0 mark is scaled again once, from its
type's stock attributes, by the current curve at its current position, and the change is logged
(`rebased <type> at x y z ...`). Far From Home's rare-monster buffs also roll once per monster now
instead of on every chunk load.

---

# Fewer champions next to idle players (1.13.0, gonkhub/gonkas-mc-nations#50)

Reported from play: a plain trapdoor-and-campfire mob farm 47k blocks out, with its owner standing
still beside the chest, gave about six Mob Champions in ten minutes, one of them legendary. The
base rate came down in the pack's own `mobchampions-common.toml` (`commonMobWeight` 800 -> 2000,
about 1 in 13 -> 1 in 31). This is the second half: standing still at a farm stops being a good
way to get champions at all.

**Idle.** `support/IdlePlayers.java` gives each online player an anchor point and restarts their
clock whenever they end a tick more than `idleRadius` (4) blocks from it. Vanilla's own idle timer
(`getLastActionTime`, what player-idle-timeout uses) was not used: swinging, using an item or just
turning the camera resets it, so a player holding attack at a kill chamber never looks idle to it.
In memory only; a relog or restart starts the clock over.

**The rule.** When a new monster rolls for either champion mod and its nearest player within
`idleRange` (128) has been idle for `idleMinutes` (3) or more, the roll only goes ahead with chance
`idleChampionMultiplier` (0.1). Thaumaturge's `winsRoll` simply answers false. Mob Champions
needs more care: a cancelled `addRandomChampion` leaves the rank unset and the join-time call site
would roll it again, so the monster is made ordinary with the mod's own `addNormalMob`, as it does
for blacklisted spawn types. Only monsters not yet in a level with no rank drawn are touched, so
champions loaded from disk are never demoted. All four values live in the `champions` section of
`omnifix-common.toml`; `idleMinutes = 0` turns the rule off.
