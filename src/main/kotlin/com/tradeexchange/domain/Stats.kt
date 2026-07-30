/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.domain

/**
 * The six permanent stats, mirroring Cobblemon's `Stats.PERMANENT`.
 *
 * This is deliberately a *copy* rather than a reference to Cobblemon's enum:
 * everything in [com.tradeexchange.domain] stays free of Minecraft and
 * Cobblemon types so the matching engine can be unit tested in a plain JVM.
 * [com.tradeexchange.integration.PokemonSnapshots] is the single place that
 * translates between the two.
 *
 * Note the British spelling of [DEFENCE] and [SPECIAL_DEFENCE] - it matches
 * Cobblemon's own enum constants, which keeps the mapping obvious.
 */
enum class StatId(
    /** Short label used in chat output, e.g. `31/31/31/31/31/31`. */
    val label: String,
    /** Names accepted from command input, lowercase. */
    val aliases: Set<String>,
) {
    HP("HP", setOf("hp", "health")),
    ATTACK("Atk", setOf("atk", "attack", "at")),
    DEFENCE("Def", setOf("def", "defence", "defense", "df")),
    SPECIAL_ATTACK("SpA", setOf("spa", "specialattack", "spatk", "sp_atk")),
    SPECIAL_DEFENCE("SpD", setOf("spd", "specialdefence", "specialdefense", "spdef", "sp_def")),
    SPEED("Spe", setOf("spe", "speed", "sp")),
    ;

    companion object {
        /** Highest attainable value for a single IV. Mirrors `IVs.MAX_VALUE`. */
        const val MAX_IV: Int = 31

        /** Highest attainable IV total across the six permanent stats. */
        const val MAX_IV_TOTAL: Int = MAX_IV * 6

        /**
         * Resolves a stat from user input, tolerant of the common spellings.
         * Returns `null` when nothing matches.
         */
        fun fromInput(raw: String): StatId? {
            val normalized = raw.trim().lowercase()
            if (normalized.isEmpty()) return null
            return entries.firstOrNull { stat ->
                normalized == stat.name.lowercase() || normalized in stat.aliases
            }
        }
    }
}
