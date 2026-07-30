/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.domain

import java.text.Normalizer

/**
 * Species name handling: normalization plus a small hand-maintained alias map.
 *
 * This is deliberately *not* a fuzzy matcher. At the scale of one Minecraft
 * server, a normalized-name map plus a short list of well-known community
 * shorthands and misspellings catches nearly everything, stays predictable,
 * and never silently matches the wrong Pokemon - which matters, because a
 * wrong species match wastes both players' time and erodes trust in the tool.
 *
 * [normalize] is applied to **both** sides of every comparison: user input and
 * Cobblemon's own `Species.name`. That means we never have to guess how
 * Cobblemon spells an identifier internally - "Mr. Mime", "mr-mime" and
 * "MrMime" all collapse to `mrmime`.
 */
object SpeciesAliases {

    /**
     * Collapses a species name to a comparison key: lowercase ASCII letters
     * and digits only.
     *
     * Handles the awkward real cases in the National Dex:
     *  - gender symbols   `Nidoran♀`  -> `nidoranf`
     *  - diacritics       `Flabébé`   -> `flabebe`
     *  - punctuation      `Farfetch'd` -> `farfetchd`, `Ho-Oh` -> `hooh`
     *  - spacing          `Tapu Koko` -> `tapukoko`, `Type: Null` -> `typenull`
     */
    fun normalize(raw: String): String {
        if (raw.isEmpty()) return ""

        // Fold the gender symbols before stripping non-ASCII, otherwise
        // Nidoran-F and Nidoran-M would both collapse to "nidoran".
        val genderFolded = raw
            .replace('♀', 'f') // female sign
            .replace('♂', 'm') // male sign

        // NFD splits "é" into "e" + combining acute, so dropping combining
        // marks leaves the base letter behind.
        val decomposed = Normalizer.normalize(genderFolded, Normalizer.Form.NFD)

        val builder = StringBuilder(decomposed.length)
        for (character in decomposed) {
            if (character.code < 128 && character.isLetterOrDigit()) {
                builder.append(character.lowercaseChar())
            }
        }
        return builder.toString()
    }

    /**
     * Normalizes [raw] and then resolves any known alias, yielding the key we
     * expect to find in Cobblemon's species list.
     */
    fun canonicalize(raw: String): String {
        val normalized = normalize(raw)
        return ALIASES[normalized] ?: normalized
    }

    /**
     * Regional-form prefixes. Cobblemon models regional variants as *forms* of
     * a base species rather than as separate species, and MVP matching is
     * species-level only, so "alolanvulpix" will not resolve. Rather than
     * silently matching a Kantonian Vulpix, callers use this to explain the
     * situation and suggest the base species.
     *
     * Returns the base-species portion, or `null` if there is no known prefix.
     */
    fun stripRegionalPrefix(raw: String): String? {
        val normalized = normalize(raw)
        for (prefix in REGIONAL_PREFIXES) {
            if (!normalized.startsWith(prefix)) continue
            val remainder = normalized.removePrefix(prefix)
            // Guard against the prefix swallowing the whole input: "alolan" on
            // its own would otherwise match the shorter "alola" and leave "n".
            if (remainder.length >= MIN_SPECIES_KEY_LENGTH) return remainder
        }
        return null
    }

    /** Shortest real species key is 3 characters (`mew`, `muk`). */
    private const val MIN_SPECIES_KEY_LENGTH = 3

    /**
     * Longest form of each region first, so `alolanvulpix` is split on `alolan`
     * rather than on `alola`.
     */
    private val REGIONAL_PREFIXES: List<String> = listOf(
        "alolan", "alola",
        "galarian", "galar",
        "hisuian", "hisui",
        "paldean", "paldea",
    )

    /**
     * Community shorthands and frequent misspellings, mapped to the normalized
     * canonical species key.
     *
     * Ground rules for adding entries: only unambiguous ones. `zard` means
     * exactly one Pokemon, so it earns a place; `char` could be Charmander,
     * Charmeleon or Charizard, so it does not.
     */
    private val ALIASES: Map<String, String> = buildMap {
        // --- Community shorthands -------------------------------------------
        put("zard", "charizard")
        put("chari", "charizard")
        put("dnite", "dragonite")
        put("ttar", "tyranitar")
        put("mence", "salamence")
        put("chomp", "garchomp")
        put("gard", "gardevoir")
        put("nape", "infernape")
        put("gren", "greninja")
        put("aegi", "aegislash")
        put("pult", "dragapult")
        put("lando", "landorus")
        put("tran", "heatran")
        put("bulba", "bulbasaur")
        put("squirt", "squirtle")
        put("mew2", "mewtwo")
        put("koko", "tapukoko")
        put("lele", "tapulele")
        put("bulu", "tapubulu")
        put("fini", "tapufini")
        put("typefull", "typenull") // long-running community joke
        put("nidof", "nidoranf")
        put("nidom", "nidoranm")

        // --- Frequent misspellings -----------------------------------------
        put("charzard", "charizard")
        put("charizrd", "charizard")
        put("charazard", "charizard")
        put("pikchu", "pikachu")
        put("pickachu", "pikachu")
        put("pikachiu", "pikachu")
        put("gengarr", "gengar")
        put("dragonight", "dragonite")
        put("draginite", "dragonite")
        put("lucarrio", "lucario")
        put("lucarion", "lucario")
        put("gardevior", "gardevoir")
        put("gardevoire", "gardevoir")
        put("tyranitarr", "tyranitar")
        put("tyrantar", "tyranitar")
        put("metagros", "metagross")
        put("metagrose", "metagross")
        put("salemence", "salamence")
        put("salamance", "salamence")
        put("garchamp", "garchomp")
        put("infernap", "infernape")
        put("grenninja", "greninja")
        put("greninga", "greninja")
        put("mimiky", "mimikyu")
        put("mimkyu", "mimikyu")
        put("corviknigh", "corviknight")
        put("dragapul", "dragapult")
        put("evee", "eevee")
        put("eeve", "eevee")
        put("umbrion", "umbreon")
        put("scisor", "scizor")
        put("gyrados", "gyarados")
        put("gyarodos", "gyarados")
        put("alakazm", "alakazam")
        put("blazikan", "blaziken")
        put("hydregion", "hydreigon")
        put("hydrigon", "hydreigon")
        put("volcorona", "volcarona")
        put("excadril", "excadrill")
        put("ferothorn", "ferrothorn")
        put("zorark", "zoroark")
        put("haxorous", "haxorus")
        put("chandalure", "chandelure")
        put("conkelldurr", "conkeldurr")
        put("snorlaxx", "snorlax")
        put("arcanin", "arcanine")
    }

    /** Exposed for the unit tests and for `/tradeexchange admin report`. */
    val aliasCount: Int
        get() = ALIASES.size
}
