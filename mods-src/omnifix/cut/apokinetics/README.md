# Cut in omnifix 1.3.0: the Apokinetics support

Gonka's MC Nations dropped Apokinetics, so none of this had anything left to patch. It is
kept whole rather than deleted because **the gonk pack still runs Apokinetics 1.0.5 with
omnifix 1.2.0**, where every file here is load-bearing: the Kinetic Pylon crashed that
server with a StackOverflowError when a kinetic network reached into an unloaded chunk.

That pack is frozen on 1.2.0 and will not take a newer jar, so nothing here needs to ship
again unless Apokinetics comes back.

## What went, and why it had to

| File | Was |
|---|---|
| `mixin/KineticPylonBlockEntityMixin.java` | Pylon block entity: load-free block entity lookups. `@Mixin(KineticPylonBlockEntity.class)` |
| `mixin/KineticPylonManagerMixin.java` | The other half of the same loop. `@Mixin(KineticPylonManager.class)` |
| `mixin/ApokineticsKineticNetworkMixin.java` | The fourth lookup, in the handler Apokinetics merges into Create's `KineticNetwork` |
| `support/ApokineticsChunkGuard.java` | The shared replacement lookup the four call sites used |
| `support/filter/FullyChargedGemAttribute.java` | "is fully charged" Create attribute filter for a maxed gem |
| `support/filter/OmniItemAttributes.java` | Registered that filter, skipping itself when Apokinetics was absent |
| `resources/assets/omnifix/lang/en_us.json` | The two strings the filter needed |

Two of the three mixins name Apokinetics classes directly, so Mixin skipped them quietly
with the mod gone ("@Mixin target ... was not found"). `ApokineticsKineticNetworkMixin` did
not: it targets Create's own `KineticNetwork` and aims at a handler Apokinetics merges into
it, with `require = 1`, so every boot of the nations server logged

    Mixin apply for mod omnifix failed omnifix.compat.mixins.json:ApokineticsKineticNetworkMixin
    InvalidInjectionException: Critical injection failure: @Redirect annotation on
    omnifix$skipUnloadedSyncTarget could not find any targets matching '(CallbackInfo)V'

which is harmless — the config is `required: false` — but reads like a real failure in a log
somebody is searching for a real failure in. That is what got it cut.

## Putting it back

Copy `src/` back over the mod's `src/`, restore the three names to the `"mixins"` array in
`omnifix.compat.mixins.json`, restore the `apokinetics` optional dependency block in
`neoforge.mods.toml`, call `OmniItemAttributes.register(modEventBus)` from `OmniFix`, and put
`apokinetics`, `Apotheosis` and `Placebo` back on the classpath in `build.sh`.
