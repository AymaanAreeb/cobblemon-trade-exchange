# Cobblemon Trade Exchange

**A trading noticeboard for Cobblemon servers.**

Post the Pokémon you're looking for and the ones you're giving away. When two players
want each other's Pokémon, both get a message and a button that opens Cobblemon's
normal trade screen.

No more shouting "LF shiny Gardevoir" into chat and hoping someone's awake.

- **Minecraft 1.21.1** · **Fabric** · needs **Cobblemon 1.7.3+**
- **Server-side only** — people joining your server don't install anything

---

## How it works

**1. Say what you want**

```
/pokewant gardevoir
```

**2. Say what you're offering**

```
/pokehave
```

This shows your Pokémon with an `[offer]` button next to each one. Click it.

**3. Get matched**

When someone's offer matches your want, you both get a message:

```
[Trade Exchange] Match for your want #K7M2P - Steve (3 completed trades)
                 has ✨ Gardevoir "Fae" (Lv50, Modest, IVs 31/28/30/31/29/27)
[Confirm trade] - opens Cobblemon's own trade screen
```

Click **[Confirm trade]**, walk up to each other, and trade normally.

---

## Installing

Put these in your server's `mods` folder:

1. `cobblemon-trade-exchange-1.0.0.jar` (this mod)
2. [Cobblemon](https://modrinth.com/mod/cobblemon) 1.7.3+ for 1.21.1
3. [Fabric API](https://modrinth.com/mod/fabric-api)

Fabric Language Kotlin is needed too, but Cobblemon already includes it — you probably
don't need to download it separately.

**Playing singleplayer?** Put the mod in your own `mods` folder as well. In singleplayer
your game *is* the server.

---

## Commands

### Finding Pokémon

| Command | What it does |
|---|---|
| `/pokewant <species>` | Post that you're looking for a Pokémon |
| `/pokewant <species> <shiny>` | ...and whether it must be shiny (`true`/`false`) |
| `/pokewant <species> <shiny> <min_ivs>` | ...and a minimum IV in every stat (0–31) |
| `/pokewant <species> <shiny> <min_ivs> <nature>` | ...and an exact nature |
| `/pokewant <species> <shiny> <min_ivs> <nature> <offering>` | ...and what you'll give back |

You can stop at any point. `/pokewant gardevoir` on its own is perfectly fine and means
"any Gardevoir".

**Examples**

```
/pokewant gardevoir                          any Gardevoir at all
/pokewant gardevoir true                     must be shiny
/pokewant gardevoir true 25                  shiny, and 25+ in every IV
/pokewant gardevoir true 25 modest           ...and Modest nature
/pokewant gardevoir true 25 modest dratini   ...and you'll trade a Dratini for it
```

### Offering Pokémon

| Command | What it does |
|---|---|
| `/pokehave` | Lists your Pokémon with a clickable `[offer]` button — **easiest way** |
| `/pokehave <slot>` | Offer a Pokémon from your party (slots 1–6) |
| `/pokehave pc <box> <slot>` | Offer one from your PC |
| `/pokehave <slot> <seeking>` | Offer it, and say what you want in return |

**Examples**

```
/pokehave              show everything you own, then click [offer]
/pokehave 1            offer whatever is in party slot 1
/pokehave pc 2 15      offer the one in PC box 2, slot 15
/pokehave 1 dratini    offer party slot 1, looking for a Dratini
```

### Managing your listings

| Command | What it does |
|---|---|
| `/pokewant list` | Show all your active listings |
| `/pokewant cancel <id>` | Remove a listing (the id looks like `#K7M2P`) |
| `/poketrade` | Show your pending matches |
| `/poketrade confirm <id>` | Open Cobblemon's trade screen with the other player |
| `/poketrade dismiss <id>` | Ignore a match but keep your listings |
| `/tradeexchange reputation [player]` | See how many trades someone has completed |

### Admin commands

Need permission level 2 (op).

| Command | What it does |
|---|---|
| `/tradeexchange config show` | Show current settings |
| `/tradeexchange config expiry <hours>` | How long listings last (default 48h) |
| `/tradeexchange config webhook <url>` | Post listings to a Discord channel |
| `/tradeexchange config webhook test` | Send a test message |
| `/tradeexchange config webhook clear` | Turn Discord off |
| `/tradeexchange admin remove <id>` | Delete someone's listing |
| `/tradeexchange admin report` | Stats: active listings, top traders, most-wanted species |

---

## How matching works

**If you don't mention something, anything goes. If you do mention it, it must match.**

| You asked for | What happens |
|---|---|
| Just a species | Any Pokémon of that species matches |
| `shiny true` | Only shiny ones |
| `shiny false` | Only non-shiny ones |
| `min_ivs 25` | Every one of the six IVs must be 25 or higher |
| A nature | Must be exactly that nature |

`min_ivs` checks **every stat**, not the average. A Pokémon with five perfect stats and
one 4 will **not** match `min_ivs 25` — which is usually what you want, since that one
bad stat is normally the dealbreaker.

You'll never be matched with your own listing.

### Typing species names

Spelling and punctuation don't matter. All of these work:

```
mrmime      Mr. Mime
farfetchd   Farfetch'd
hooh        Ho-Oh
typenull    Type: Null
flabebe     Flabébé
```

Common nicknames and typos work too: `zard` → Charizard, `ttar` → Tyranitar,
`chomp` → Garchomp, `charzard` → Charizard, `hydregion` → Hydreigon.

**Regional forms aren't supported yet.** `/pokewant alolanvulpix` will tell you to try
`Vulpix` instead, rather than quietly matching you with the wrong one.

---

## Staying safe from scams

- **You can only list Pokémon you actually own.** Listings point at a real Pokémon in
  your party or PC — you can't type in a fake one.
- **Ownership is checked again before every trade.** If you traded it away or released it
  since listing, the listing is cancelled and both players are told why.
- **Nothing trades automatically.** Confirming a match just opens Cobblemon's normal trade
  screen. You always see what's actually being offered before you accept.
- **One Pokémon, one listing.** You can't promise the same Pokémon to several people.
- **Completed trades are counted** and shown next to player names, so you can see who's
  traded before.

---

## Settings

Edit `config/tradeexchange.json`, or use the admin commands above.

| Setting | Default | What it does |
|---|---|---|
| `listingExpiryHours` | `48` | How long listings last |
| `maxActiveListingsPerPlayer` | `10` | Stops one person flooding the board |
| `matchConfirmTimeoutMinutes` | `10` | How long you have to confirm a match |
| `allowPcListings` | `true` | Allow offering Pokémon from the PC, not just the party |
| `showTitleOnMatch` | `true` | Show a big on-screen message on a match |
| `discordWebhookUrl` | `""` | Post listings and matches to Discord |

---

## Things to know

**You need to stand near each other to trade.** That's Cobblemon's rule, not ours. If
you confirm a match from across the map, it'll tell you.

**The Pokémon has to be in your party to trade it.** Cobblemon's trade screen can't reach
your PC. You can still *list* a PC Pokémon — you'll just be asked to move it into your
party when someone wants it.

**Listings are saved per world**, in `<world>/tradeexchange/`. They survive restarts and
come along with a world backup.

---

## Why Minecraft 1.21.1?

Cobblemon hasn't been released for anything newer. Its latest build is 1.7.3 for 1.21.1,
so that's the newest version an addon can work with.

---

## Building it yourself

Needs **JDK 21+**.

```bash
./gradlew build       # makes the jar in build/libs/
./gradlew test        # runs the tests
./gradlew runServer   # test server
```

### Porting to NeoForge

Most of the code doesn't care which mod loader it's on. Only `TradeExchange.kt` uses
Fabric-specific hooks (commands, server start/stop, ticking, player join) — swap those
four for their NeoForge equivalents and change `fabric.mod.json` to `neoforge.mods.toml`.
Cobblemon publishes a NeoForge build under the same API, and you'd use Kotlin for Forge
instead of Fabric Language Kotlin.

---

## License

[MPL-2.0](LICENSE), the same license Cobblemon uses.

Cobblemon is a fan project, not affiliated with Nintendo, Game Freak, The Pokémon Company
or Mojang. This addon is the same — it ships none of their files and only uses Cobblemon's
public API.
