/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.domain

import com.tradeexchange.domain.Fixtures.ALICE
import com.tradeexchange.domain.Fixtures.BOB
import com.tradeexchange.domain.Fixtures.CARLA
import com.tradeexchange.domain.Fixtures.NOW
import com.tradeexchange.domain.Fixtures.ONE_HOUR
import com.tradeexchange.domain.Fixtures.criteria
import com.tradeexchange.domain.Fixtures.haveListing
import com.tradeexchange.domain.Fixtures.ivs
import com.tradeexchange.domain.Fixtures.snapshot
import com.tradeexchange.domain.Fixtures.wantListing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MatchEngineTest {

    // ------------------------------------------------------------- species

    @Test
    fun `species must agree`() {
        val evaluation = MatchEngine.evaluateCriteria(
            criteria = criteria(species = "Gardevoir"),
            offered = snapshot(species = "Gallade"),
        )
        assertFalse(evaluation.matched)
        assertEquals(MatchCriterion.SPECIES, evaluation.failedOn)
    }

    @Test
    fun `species comparison ignores spelling and punctuation`() {
        // "Mr. Mime" typed as "mrmime" must still match.
        val evaluation = MatchEngine.evaluateCriteria(
            criteria = criteria(species = "mrmime"),
            offered = snapshot(species = "Mr. Mime"),
        )
        assertTrue(evaluation.matched, "normalized species names should match")
    }

    @Test
    fun `bare species want matches any individual of that species`() {
        val evaluation = MatchEngine.evaluateCriteria(
            criteria = criteria(species = "Gardevoir"),
            offered = snapshot(species = "Gardevoir", shiny = true, nature = "adamant", ivs = ivs(3)),
        )
        assertTrue(evaluation.matched, "an unstated field is a wildcard")
    }

    // --------------------------------------------------------------- shiny

    @Test
    fun `shiny required excludes non-shiny`() {
        val evaluation = MatchEngine.evaluateCriteria(
            criteria = criteria(requireShiny = true),
            offered = snapshot(shiny = false),
        )
        assertEquals(MatchCriterion.SHINY, evaluation.failedOn)
    }

    @Test
    fun `shiny required accepts shiny`() {
        assertTrue(
            MatchEngine.evaluateCriteria(
                criteria = criteria(requireShiny = true),
                offered = snapshot(shiny = true),
            ).matched,
        )
    }

    @Test
    fun `shiny false really does exclude shinies`() {
        // Some players specifically do not want the shiny variant; "false" is a
        // requirement, not an absence of one.
        val evaluation = MatchEngine.evaluateCriteria(
            criteria = criteria(requireShiny = false),
            offered = snapshot(shiny = true),
        )
        assertEquals(MatchCriterion.SHINY, evaluation.failedOn)
    }

    @Test
    fun `shiny unspecified matches either`() {
        assertTrue(MatchEngine.evaluateCriteria(criteria(), snapshot(shiny = true)).matched)
        assertTrue(MatchEngine.evaluateCriteria(criteria(), snapshot(shiny = false)).matched)
    }

    // -------------------------------------------------------------- nature

    @Test
    fun `nature must be exact when stated`() {
        val evaluation = MatchEngine.evaluateCriteria(
            criteria = criteria(nature = "modest"),
            offered = snapshot(nature = "adamant"),
        )
        assertEquals(MatchCriterion.NATURE, evaluation.failedOn)
    }

    @Test
    fun `nature matches case-insensitively`() {
        assertTrue(
            MatchEngine.evaluateCriteria(
                criteria = criteria(nature = "MODEST"),
                offered = snapshot(nature = "modest"),
            ).matched,
        )
    }

    @Test
    fun `unreadable nature cannot satisfy a nature requirement`() {
        val evaluation = MatchEngine.evaluateCriteria(
            criteria = criteria(nature = "modest"),
            offered = snapshot(nature = null),
        )
        assertEquals(MatchCriterion.NATURE, evaluation.failedOn)
    }

    // ----------------------------------------------------------------- IVs

    @Test
    fun `iv floor applies to every stat`() {
        // Five perfect stats and one bad one must fail a 25 floor: this is the
        // whole point of using the weakest stat rather than the total.
        val evaluation = MatchEngine.evaluateCriteria(
            criteria = criteria(minIvs = 25),
            offered = snapshot(ivs = ivs(31, StatId.SPEED to 4)),
        )
        assertEquals(MatchCriterion.IVS, evaluation.failedOn)
    }

    @Test
    fun `iv floor is inclusive`() {
        assertTrue(
            MatchEngine.evaluateCriteria(
                criteria = criteria(minIvs = 25),
                offered = snapshot(ivs = ivs(25)),
            ).matched,
            "meeting the minimum exactly should match",
        )
    }

    @Test
    fun `iv floor of zero matches anything`() {
        assertTrue(
            MatchEngine.evaluateCriteria(
                criteria = criteria(minIvs = 0),
                offered = snapshot(ivs = ivs(0)),
            ).matched,
        )
    }

    // ---------------------------------------------------------- reciprocal

    @Test
    fun `reciprocal species conflict is rejected`() {
        val evaluation = MatchEngine.evaluateCriteria(
            criteria = criteria(offering = "Ralts"),
            offered = snapshot(),
            seekingKey = SpeciesAliases.normalize("Dratini"),
        )
        assertEquals(MatchCriterion.RECIPROCAL, evaluation.failedOn)
    }

    @Test
    fun `reciprocal agreement matches`() {
        assertTrue(
            MatchEngine.evaluateCriteria(
                criteria = criteria(offering = "Dratini"),
                offered = snapshot(),
                seekingKey = SpeciesAliases.normalize("dratini"),
            ).matched,
        )
    }

    @Test
    fun `reciprocal is ignored when either side is silent`() {
        assertTrue(
            MatchEngine.evaluateCriteria(
                criteria = criteria(offering = "Ralts"),
                offered = snapshot(),
                seekingKey = null,
            ).matched,
            "a haver open to offers should not be filtered out",
        )
        assertTrue(
            MatchEngine.evaluateCriteria(
                criteria = criteria(offering = null),
                offered = snapshot(),
                seekingKey = SpeciesAliases.normalize("Dratini"),
            ).matched,
            "a wanter who did not say what they offer should still be matched",
        )
    }

    // --------------------------------------------------- cross-cutting rules

    @Test
    fun `a player is never matched with themselves`() {
        val evaluation = MatchEngine.evaluate(
            want = wantListing(player = ALICE),
            have = haveListing(player = ALICE),
            now = NOW,
        )
        assertEquals(MatchCriterion.SAME_PLAYER, evaluation.failedOn)
    }

    @Test
    fun `expired listings do not match`() {
        val evaluation = MatchEngine.evaluate(
            want = wantListing(expiresAt = NOW - 1),
            have = haveListing(),
            now = NOW,
        )
        assertEquals(MatchCriterion.NOT_ACTIVE, evaluation.failedOn)
    }

    @Test
    fun `cancelled listings do not match`() {
        val evaluation = MatchEngine.evaluate(
            want = wantListing(),
            have = haveListing(status = ListingStatus.CANCELLED),
            now = NOW,
        )
        assertEquals(MatchCriterion.NOT_ACTIVE, evaluation.failedOn)
    }

    @Test
    fun `two listings on the same side never match`() {
        val evaluation = MatchEngine.evaluate(
            want = wantListing(),
            have = wantListing(id = "WANT2", player = BOB),
            now = NOW,
        )
        assertEquals(MatchCriterion.SAME_SIDE, evaluation.failedOn)
    }

    // -------------------------------------------------------------- finding

    @Test
    fun `findMatches works from either side of the book`() {
        val want = wantListing(player = ALICE, criteria = criteria(species = "Gardevoir"))
        val have = haveListing(player = BOB, offered = snapshot(species = "Gardevoir"))

        assertEquals(1, MatchEngine.findMatches(want, listOf(have), NOW).size)
        assertEquals(
            1,
            MatchEngine.findMatches(have, listOf(want), NOW).size,
            "a new offer should find waiting wants too",
        )
    }

    @Test
    fun `findMatches assigns sides correctly when starting from a have listing`() {
        val want = wantListing(player = ALICE)
        val have = haveListing(player = BOB)

        val candidate = MatchEngine.findMatches(have, listOf(want), NOW).single()
        assertEquals(ListingSide.WANT, candidate.want.side)
        assertEquals(ListingSide.HAVE, candidate.have.side)
        assertEquals(ALICE, candidate.want.playerUuid)
        assertEquals(BOB, candidate.have.playerUuid)
    }

    @Test
    fun `findMatches ignores listings on the same side`() {
        val want = wantListing(player = ALICE)
        val otherWant = wantListing(id = "WANT2", player = BOB)
        assertTrue(MatchEngine.findMatches(want, listOf(otherWant), NOW).isEmpty())
    }

    @Test
    fun `an inactive listing finds nothing`() {
        val want = wantListing(status = ListingStatus.EXPIRED)
        assertTrue(MatchEngine.findMatches(want, listOf(haveListing()), NOW).isEmpty())
    }

    // -------------------------------------------------------------- ranking

    @Test
    fun `better ivs rank higher`() {
        val want = wantListing(criteria = criteria(minIvs = 10))
        val decent = haveListing(
            id = "HAVEA",
            player = BOB,
            offered = snapshot(ivs = ivs(15), pokemonUuid = "p-1"),
        )
        val excellent = haveListing(
            id = "HAVEB",
            player = CARLA,
            offered = snapshot(ivs = ivs(30), pokemonUuid = "p-2"),
        )

        val ranked = MatchEngine.findMatches(want, listOf(decent, excellent), NOW)
        assertEquals(listOf("HAVEB", "HAVEA"), ranked.map { it.have.id })
    }

    @Test
    fun `a satisfied shiny request outranks raw iv quality`() {
        // Someone who asked for a shiny should hear about the shiny first, even
        // if a non-shiny with better IVs is also on the book.
        val want = wantListing(criteria = criteria(requireShiny = null))
        val shinyRequestWant = wantListing(id = "WANT2", criteria = criteria(requireShiny = true))

        val shinyPoor = snapshot(shiny = true, ivs = ivs(10), pokemonUuid = "p-shiny")
        assertTrue(
            MatchEngine.score(shinyRequestWant.criteria!!, shinyPoor) >
                MatchEngine.score(want.criteria!!, snapshot(ivs = ivs(20), pokemonUuid = "p-plain")),
        )
    }

    @Test
    fun `ties break towards the older listing`() {
        val want = wantListing(createdAt = NOW - ONE_HOUR)
        val older = haveListing(id = "HAVEA", player = BOB, createdAt = NOW - 5_000)
        val newer = haveListing(id = "HAVEB", player = CARLA, createdAt = NOW - 1_000)

        val ranked = MatchEngine.findMatches(want, listOf(newer, older), NOW)
        assertEquals(
            listOf("HAVEA", "HAVEB"),
            ranked.map { it.have.id },
            "equal scores should reward whoever waited longer",
        )
    }

    @Test
    fun `ordering is deterministic for identical listings`() {
        val want = wantListing()
        val first = haveListing(id = "AAAAA", player = BOB)
        val second = haveListing(id = "BBBBB", player = CARLA)

        val forward = MatchEngine.findMatches(want, listOf(first, second), NOW).map { it.have.id }
        val reversed = MatchEngine.findMatches(want, listOf(second, first), NOW).map { it.have.id }
        assertEquals(forward, reversed, "input order must not affect the result")
    }

    @Test
    fun `score is zero-based and never negative`() {
        val score = MatchEngine.score(criteria(), snapshot(ivs = ivs(0)))
        assertTrue(score >= 0, "score was $score")
    }

    @Test
    fun `rejected evaluations carry no score`() {
        val evaluation = MatchEngine.evaluateCriteria(criteria(species = "Ralts"), snapshot(species = "Gardevoir"))
        assertEquals(0, evaluation.score)
        assertFalse(evaluation.matched)
    }

    @Test
    fun `matched evaluations carry no failure reason`() {
        val evaluation = MatchEngine.evaluateCriteria(criteria(), snapshot())
        assertTrue(evaluation.matched)
        assertNull(evaluation.failedOn)
    }

    // ------------------------------------------------- realistic end-to-end

    @Test
    fun `a specific competitive want only matches the right individual`() {
        // "Shiny Modest Gardevoir, 25+ across the board."
        val want = wantListing(
            criteria = criteria(species = "Gardevoir", requireShiny = true, minIvs = 25, nature = "modest"),
        )

        val wrongNature = haveListing(
            id = "HAVE1",
            player = BOB,
            offered = snapshot(shiny = true, nature = "timid", ivs = ivs(31), pokemonUuid = "p-1"),
        )
        val notShiny = haveListing(
            id = "HAVE2",
            player = CARLA,
            offered = snapshot(shiny = false, nature = "modest", ivs = ivs(31), pokemonUuid = "p-2"),
        )
        val oneWeakStat = haveListing(
            id = "HAVE3",
            player = "44444444-4444-4444-4444-444444444444",
            offered = snapshot(
                shiny = true,
                nature = "modest",
                ivs = ivs(31, StatId.HP to 24),
                pokemonUuid = "p-3",
            ),
        )
        val perfect = haveListing(
            id = "HAVE4",
            player = "55555555-5555-5555-5555-555555555555",
            offered = snapshot(shiny = true, nature = "modest", ivs = ivs(27), pokemonUuid = "p-4"),
        )

        val matches = MatchEngine.findMatches(
            want,
            listOf(wrongNature, notShiny, oneWeakStat, perfect),
            NOW,
        )
        assertEquals(listOf("HAVE4"), matches.map { it.have.id })
    }
}
