/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.domain

import kotlin.random.Random

/**
 * Generates the short ids players type into `/pokewant cancel <id>`.
 *
 * The alphabet omits `0/O`, `1/I/L` and `U` so an id read off chat, or out of a
 * screenshot, cannot be mistyped into a different valid id. Ids are matched
 * case-insensitively on input.
 */
class ShortIdGenerator(
    private val random: Random = Random.Default,
    private val length: Int = DEFAULT_LENGTH,
) {
    init {
        require(length >= 3) { "short ids need at least 3 characters, got $length" }
    }

    /**
     * Produces an id that [isTaken] rejects, widening the id if the space is
     * unexpectedly crowded so this can never spin forever.
     */
    fun generate(isTaken: (String) -> Boolean): String {
        var width = length
        var attempts = 0
        while (true) {
            val candidate = buildString(width) {
                repeat(width) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
            }
            if (!isTaken(candidate)) return candidate

            attempts++
            if (attempts % ATTEMPTS_BEFORE_WIDENING == 0) width++
        }
    }

    companion object {
        /** 5 characters over a 31-symbol alphabet is ~28.6 million ids. */
        const val DEFAULT_LENGTH: Int = 5
        private const val ATTEMPTS_BEFORE_WIDENING = 8
        const val ALPHABET: String = "23456789ABCDEFGHJKMNPQRSTVWXYZ"

        /** Normalizes player input so ids are case- and whitespace-insensitive. */
        fun normalize(raw: String): String = raw.trim().uppercase()
    }
}
