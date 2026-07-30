# Cobblemon Trade Exchange

A want/have matching board for [Cobblemon](https://modrinth.com/mod/cobblemon) trading.

Cobblemon's built-in trading is a face-to-face screen: it works well once two players have already
found each other and agreed on a deal. Finding each other is the part it does not help with, and on
most servers that gap is filled by shouting into chat and hoping.

Trade Exchange fills it. Players post what they are looking for and what they are offering; when two
listings line up, both players are notified and handed straight to Cobblemon's own trade screen.

**Server-side only.** Everything players see is delivered with vanilla packets, so people joining
your server install nothing.

---

## Why Minecraft 1.21.1 and not 26.2

The project brief targeted Minecraft 26.2 / Java 25 / Loom 1.17 and asked for the numbers to be
verified live before scaffolding. They were, and the verification changed the target:

- Cobblemon's own Maven (`maven.impactdev.net`, metadata read 2026-07-29) publishes
  `1.7.3+1.21.1` as its newest release and `1.8.0+1.21.1-SNAPSHOT` as its newest snapshot.
  **Every Cobblemon artifact ever published targets 1.19.2, 1.20.1 or 1.21.1.** There is no 26.x
  build.
- Modrinth lists Cobblemon's supported game versions as 1.21.1, 1.20.1 and 1.19.2.
- The live addon ecosystem (CobbleStats, Raid Dens, Tim Core, Ride On) is all on 1.21.1.

An addon cannot compile or run against a parent mod that does not exist for its Minecraft version, so
this targets **Minecraft 1.21.1 with Cobblemon 1.7.3**, which is where the players actually are.

The 2026 toolchain notes in the brief were still correct and are applied — just to the 1.21.1 branch
of them:

| Piece | Value | Note |
|---|---|---|
| Minecraft | 1.21.1 | newest version Cobblemon supports |
| Cobblemon | 1.7.3+1.21.1 | `com.cobblemon:fabric` |
| Loom plugin | `net.fabricmc.fabric-loom-remap` 1.17.17 | see below |
| Gradle | 9.5.1 | wrapper included |
| Java | 21 | `options.release = 21` |
| Fabric Loader | 0.19.3 | |
| Fabric API | 0.116.15+1.21.1 | |
| Kotlin | 2.4.10 compiler, API level pinned to 2.2 | see below |

Two details worth spelling out, because following the brief's summary literally would break the build:

- **Loom 1.17 ships two plugins.** `net.fabricmc.fabric-loom` is the non-remapping one for 26.1+,
  where official Mojang mappings are native. A 1.21.1 target needs
  `net.fabricmc.fabric-loom-remap`, keeps `mappings loom.officialMojangMappings()`, and keeps
  `modImplementation` and `remapJar` — because 1.21.1-era mods, Cobblemon included, are published in
  intermediary and must be remapped. The `remapJar` → `jar` and `modImplementation` →
  `implementation` migration applies to 26.x targets, not here. (Both plugin variants are confirmed
  present on Fabric's Maven at 1.17.17.)
- **Kotlin is compiled at API level 2.2**, not at the compiler's own level. Cobblemon 1.7.3 bundles
  Fabric Language Kotlin `1.13.6+kotlin.2.2.20` as a nested jar, and on many servers that bundled
  copy is the only Kotlin runtime present. Pinning `apiVersion`/`languageVersion` to 2.2 makes it a
  compile error to call a stdlib function that would be missing at runtime.

---

## Installing

Server side only. Drop into the server's `mods/` folder:

1. `cobblemon-trade-exchange-<version>.jar`
2. [Cobblemon](https://modrinth.com/mod/cobblemon) 1.7.3 or newer for 1.21.1
3. [Fabric API](https://modrinth.com/mod/fabric-api) 0.116.6+1.21.1 or newer
4. [Fabric Language Kotlin](https://modrinth.com/mod/fabric-language-kotlin) 1.13.6 or newer —
   Cobblemon bundles a copy, so you may already have this covered

Clients need nothing beyond whatever they already need for Cobblemon. Works in singleplayer and on
LAN too.

---

## Commands

### Posting what you want

```
/pokewant <species> [shiny] [min_ivs] [nature] [offering]
```

The optional arguments are positional, so you can stop at any point:

```
/pokewant Gardevoir                          any Gardevoir
/pokewant Gardevoir true                     shiny only
/pokewant Gardevoir true 25                  shiny, and 25+ in every IV
/pokewant Gardevoir true 25 modest           ...and Modest
/pokewant Gardevoir true 25 modest Dratini   ...and you are offering a Dratini
```

### Posting what you have

```
/pokehave                            list everything you own, click one to offer it
/pokehave <party slot> [seeking]     offer a party Pokemon, slots 1-6
/pokehave pc <box> <slot> [seeking]  offer one from your PC
/pokehave uuid <uuid> [seeking]      offer by Pokemon UUID
```

`/pokehave` with no arguments is the easy path: it prints your party and PC with a clickable
`[offer]` next to each Pokemon.

### Managing listings and matches

```
/pokewant list                 your active listings (also /pokehave list)
/pokewant cancel <id>          remove a listing
/poketrade                     your pending matches, with confirm buttons
/poketrade confirm <id>        re-check ownership, then open Cobblemon's trade screen
/poketrade dismiss <id>        dismiss a match, keeping your listings
/tradeexchange reputation [player]
```

### Admin (permission level 2)

```
/tradeexchange config show
/tradeexchange config expiry <hours>
/tradeexchange config webhook <url>
/tradeexchange config webhook test
/tradeexchange config webhook clear
/tradeexchange admin remove <id>
/tradeexchange admin report
```

`admin report` gives active counts, pending matches, the top traders, and the most-wanted species —
which is usually the most interesting number on a trading server.

---

## How matching works

**An unstated field is a wildcard; a stated field is a hard requirement.** There is no partial credit
and no "close enough". If someone asks for a Modest Gardevoir with 25+ IVs, they are never pinged
about an Adamant one.

| Field | Rule |
|---|---|
| Species | Must match exactly, after normalization and aliasing |
| `shiny` | `true` requires shiny, `false` requires **not** shiny, omitted matches either |
| `min_ivs` | A floor **every one of the six IVs** must meet or exceed |
| `nature` | Exact match when stated |
| `offering` / `seeking` | Enforced only when *both* players named a species, and then they must agree |

`min_ivs` is a floor across all six stats rather than a total, because that is what players mean by
"25+ IVs". A Pokemon with five perfect stats and one 4 does not satisfy `min_ivs 25` — which is the
point, since an IV total would have let it through.

### Species names

Names are normalized on both sides of every comparison, so spelling and punctuation do not matter:
`Mr. Mime` / `mrmime`, `Farfetch'd` / `farfetchd`, `Ho-Oh` / `hooh`, `Type: Null` / `typenull`.
Accents fold too, so `Flabébé` and `flabebe` are the same key. `Nidoran♀` and `Nidoran♂` stay
distinct.

On top of that there is a small hand-maintained alias table for community shorthands (`zard`, `ttar`,
`chomp`, `koko`) and frequent misspellings (`charzard`, `hydregion`, `gardevior`, `evee`). It is
deliberately not a fuzzy matcher: only unambiguous aliases are included, so `zard` resolves but
`char` — which could be three different Pokemon — does not.

**Regional forms are not matched separately.** Cobblemon models them as forms of a base species, and
matching is species-level in this version. Rather than quietly matching an Alolan Vulpix want to a
Kantonian Vulpix, `/pokewant alolanvulpix` fails with a message pointing you at `Vulpix`.

### Ranking

Only pairings that already satisfy every stated requirement are ranked. Among those: a want whose
specific request was satisfied ranks above a bare species want, better IVs rank above worse (weakest
stat first, total as a tie-break), and equal scores go to whoever has been waiting longer. Only the
single best match is surfaced per new listing — a notification for every possible pairing would train
people to ignore notifications — and the runner-up count is mentioned instead.

---

## Trust and safety

The design assumption is that bait-and-switch is the failure mode worth engineering against.

- **Listings point at real Pokemon.** A `HAVE` listing stores the Pokemon's UUID, not a description.
  You cannot list something you do not own, and there is no free-text listing path at all.
- **Ownership is re-checked at confirmation time**, not just at listing time. If the Pokemon has since
  been traded, released, or marked untradeable, the listing is closed as invalidated and both players
  are told plainly — instead of the other player finding out at the trade screen.
- **Cobblemon's own trade lock is honoured.** A Pokemon with `tradeable = false` cannot be listed.
- **One Pokemon, one open listing.** The same Pokemon cannot be promised to several people at once.
- **Nothing is ever auto-traded.** Confirming a match only asks Cobblemon to open its own trade
  screen. Both players pick their own Pokemon and see what is on the table before accepting.
- **Offers are deliberately not pre-filled.** `ActiveTrade.updateOffer` would technically allow
  forcing both Pokemon onto the table, but the client's trade screen drives its own selection state,
  so doing that risks desyncing what a player sees from what the server thinks is offered. On the one
  screen whose entire job is letting someone verify a trade before accepting it, that is not a risk
  worth taking. Instead the match notification names exactly which Pokemon to look for, including its
  nickname and IV spread.
- **A reputation counter, not a rating.** It only counts completed trades, and only when Cobblemon
  itself reports one. There is no way for one player to lower another's number — a score that can be
  pushed down becomes a harassment tool.
- **A one-time safety notice** on a player's first confirmed match.
- **Webhook URLs are never echoed back** into chat or command output, and must be HTTPS URLs on a
  Discord host.
- **No real-money trading, anywhere.** Out of scope by design.

Two consequences of using Cobblemon's real trade flow, rather than working around it:

- **You must be near each other.** Cobblemon enforces `config.tradeMaxDistance` on trade requests.
  Confirming a match from across the map tells you so.
- **The Pokemon must be in the party.** Cobblemon's trade screen only exchanges party Pokemon. You can
  still *list* from your PC; confirming just asks you to move it into your party first, before anyone's
  time is wasted.

---

## Configuration

`config/tradeexchange.json`, created on first run.

| Key | Default | Meaning |
|---|---|---|
| `listingExpiryHours` | `48` | How long a listing stays on the book |
| `maxActiveListingsPerPlayer` | `10` | Anti-spam ceiling |
| `matchConfirmTimeoutMinutes` | `10` | How long a surfaced match stays confirmable |
| `nativeTradeRequestExpirySeconds` | `60` | Expiry passed to Cobblemon's trade request |
| `closedListingRetentionHours` | `72` | How long closed listings are kept before pruning |
| `showTitleOnMatch` | `true` | On-screen title as well as chat |
| `antiScamReminder` | `true` | One-time safety notice |
| `allowPcListings` | `true` | Allow listing PC Pokemon, not just party |
| `discordWebhookUrl` | `""` | Blank disables webhooks entirely |
| `webhookOnNewListing` | `true` | Post new listings |
| `webhookOnMatch` | `true` | Post matches |

Every value is clamped to a sane range on load, unknown keys are ignored, and a corrupt file falls
back to defaults with a log warning rather than stopping the server from booting.

### Discord webhook

```
/tradeexchange config webhook https://discord.com/api/webhooks/...
/tradeexchange config webhook test
```

Delivery is fire-and-forget on a single daemon thread: the server thread only ever enqueues.
Transient failures (timeouts, 5xx, 429 with `Retry-After`) are retried with exponential backoff; a
4xx is treated as misconfiguration, logged once, and dropped. `allowed_mentions` is always empty, so
no listing text can ping a Discord role.

---

## Data storage

`<world>/tradeexchange/listings.json` and `reputation.json`.

Flat JSON rather than SQLite: the whole book is already in memory, it is tens to low thousands of rows,
a plain file keeps a native JDBC driver out of the jar, it is readable and hand-fixable by an admin,
and it travels with a world backup automatically. Records are written field by field with an explicit
schema version, writes go through a temp file and an atomic move, and a row that fails to parse is
skipped with a warning rather than costing you the whole book.

---

## Building

Requires **JDK 21 or newer** on `PATH` or as `JAVA_HOME`. Gradle 9.5.1 comes down via the wrapper.

```bash
./gradlew build          # jar in build/libs/
./gradlew test           # matching engine tests, no Minecraft needed
./gradlew runServer      # dev server
./gradlew runClient      # dev client (singleplayer)
```

The first build downloads Minecraft, remaps it, and pulls Cobblemon (~145 MB), so expect it to take a
while and need a few GB free.

### Tests

`src/test/kotlin` covers the matching rules, species normalization and aliasing, the listing book's
expiry and match bookkeeping, id generation, and the reputation ledger — roughly 90 cases. They run in
a plain JVM with no game harness, which is possible because everything in `com.tradeexchange.domain`
is free of Minecraft and Cobblemon types. `PokemonSnapshot` is the boundary: `Pokemon.toSnapshot()`
in the integration layer is the only place the two type systems meet.

---

## Layout

```
domain/         pure Kotlin: listings, matching, ranking, ids, reputation. No game types.
integration/    the Cobblemon boundary: species/nature lookup, ownership validation, snapshots
service/        orchestration: listing lifecycle, surfacing matches, confirmation, trade events
store/          JSON persistence per world
command/        the Brigadier tree
notify/         chat, titles, Discord webhook
ui/             chat component construction
config/         config file
```

No mixins, and no client-side code.

---

## Porting to NeoForge later

Cobblemon publishes `com.cobblemon:neoforge` alongside `com.cobblemon:fabric`, and NeoForge builds
need [Kotlin for Forge](https://github.com/thedarkcolour/KotlinForForge) in place of Fabric Language
Kotlin. The work is small and concentrated, because the platform-specific surface was kept thin on
purpose:

- `domain/`, `store/`, `ui/`, `config/` — **no changes**. They touch no loader API.
- `integration/` — **no changes**. Cobblemon's API is the same on both loaders.
- `command/` — **no changes**. Brigadier is vanilla; only registration differs.
- `TradeExchange.kt` — the only real work. Swap the four Fabric hooks for their NeoForge
  equivalents: `CommandRegistrationCallback` → `RegisterCommandsEvent`, `SERVER_STARTED` /
  `SERVER_STOPPING` → `ServerStartedEvent` / `ServerStoppingEvent`, `END_SERVER_TICK` →
  `ServerTickEvent.Post`, `ServerPlayConnectionEvents.JOIN` → `PlayerEvent.PlayerLoggedInEvent`.
  `@Mod` annotation instead of `ModInitializer`, and `neoforge.mods.toml` instead of
  `fabric.mod.json`.
- `build.gradle` — NeoGradle or Architectury Loom, and `modImplementation "com.cobblemon:neoforge:…"`.

If you would rather do it once: move `TradeExchange.kt` behind a small `PlatformHooks` interface and
run both loaders from a shared Architectury `common` module. That is the right call only if you intend
to maintain both long-term; Cobblemon's own team recommends Fabric for performance, so shipping Fabric
first and porting on demand is the cheaper path.

---

## Before you publish

`fabric.mod.json` has an `authors` field and no `contact` block. Add your own homepage/sources links
there, and set `maven_group` in `gradle.properties` if you want something other than
`com.tradeexchange`.

---

## License

[MPL-2.0](LICENSE), matching Cobblemon, whose license requires derivative and dependent source files
to stay under the same terms.

Cobblemon is a fan project and is not affiliated with Nintendo, Game Freak, The Pokémon Company or
Mojang. This addon inherits that status and ships none of their assets — it only calls Cobblemon's
public API.
