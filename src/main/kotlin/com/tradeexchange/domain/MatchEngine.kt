/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.domain

/** The rule that rejected a pairing, for diagnostics and admin output. */
enum class MatchCriterion {
    SPECIES,
    SHINY,
    NATURE,
    IVS,

    /** Both sides named what they wanted in return, and the two disagreed. */
    RECIPROCAL,

    /** A player cannot be matched against their own listing. */
    SAME_PLAYER,

    /** One of the listings is cancelled, expired, or already resolved. */
    NOT_ACTIVE,

    /** The two listings are on the same side of the book. */
    SAME_SIDE,
}

/**
 * Outcome of evaluating one WANT against one HAVE.
 *
 * [score] is only meaningful when [matched] is true; higher is a better match.
 */
data class MatchEvaluation(
    val matched: Boolean,
    val failedOn: MatchCriterion? = null,
    val score: Int = 0,
) {
    init {
        require(matched == (failedOn == null)) {
            "a MatchEvaluation must have a failure reason exactly when it did not match"
        }
    }

    companion object {
        fun rejected(criterion: MatchCriterion): MatchEvaluation =
            MatchEvaluation(matched = false, failedOn = criterion)

        fun matched(score: Int): MatchEvaluation = MatchEvaluation(matched = true, score = score)
    }
}

/** A confirmed pairing, ready to be surfaced to both players. */
data class MatchCandidate(
    val want: Listing,
    val have: Listing,
    val score: Int,
) {
    init {
        require(want.side == ListingSide.WANT) { "want side mismatch on listing ${want.id}" }
        require(have.side == ListingSide.HAVE) { "have side mismatch on listing ${have.id}" }
    }
}

/**
 * The heart of the addon, and deliberately the most boring part of it.
 *
 * Every rule is total and side-effect free, and no Minecraft or Cobblemon type
 * appears anywhere in this file, so the whole thing is exercised by plain JUnit
 * in `src/test/kotlin` with no game harness.
 *
 * Matching philosophy: **a want's unstated field is a wildcard, and a stated
 * field is a hard requirement.** There is no partial credit and no
 * "close enough" - if a player asks for a Modest Ralts with 25+ IVs, they never
 * get pinged about an Adamant one. Ranking only ever chooses between pairings
 * that already satisfy every stated requirement.
 */
object MatchEngine {

    /**
     * Tests one WANT listing against one HAVE listing, including the
     * cross-cutting rules (same player, same side, still active).
     */
    fun evaluate(want: Listing, have: Listing, now: Long): MatchEvaluation {
        if (want.side == have.side) return MatchEvaluation.rejected(MatchCriterion.SAME_SIDE)
        if (want.side != ListingSide.WANT) return MatchEvaluation.rejected(MatchCriterion.SAME_SIDE)
        if (want.playerUuid == have.playerUuid) return MatchEvaluation.rejected(MatchCriterion.SAME_PLAYER)
        if (!want.isActiveAt(now) || !have.isActiveAt(now)) {
            return MatchEvaluation.rejected(MatchCriterion.NOT_ACTIVE)
        }

        return evaluateCriteria(
            criteria = want.criteria!!,
            offered = have.offered!!,
            seekingKey = have.seekingKey,
        )
    }

    /**
     * The pure rule set, independent of listing bookkeeping.
     *
     * @param seekingKey what the HAVE side wants in return, or `null` if open to offers.
     */
    fun evaluateCriteria(
        criteria: WantCriteria,
        offered: PokemonSnapshot,
        seekingKey: String? = null,
    ): MatchEvaluation {
        // 1. Species must agree exactly, after alias normalization.
        if (criteria.speciesKey != offered.speciesKey) {
            return MatchEvaluation.rejected(MatchCriterion.SPECIES)
        }

        // 2. Shiny: null is a wildcard; otherwise it is an exact requirement in
        //    both directions, so `shiny:false` really does exclude shinies.
        val requiredShiny = criteria.requireShiny
        if (requiredShiny != null && requiredShiny != offered.shiny) {
            return MatchEvaluation.rejected(MatchCriterion.SHINY)
        }

        // 3. Nature: exact when stated. An offered Pokemon with an unreadable
        //    nature can never satisfy a stated nature requirement.
        val requiredNature = criteria.natureKey
        if (requiredNature != null && requiredNature != offered.natureKey) {
            return MatchEvaluation.rejected(MatchCriterion.NATURE)
        }

        // 4. IVs: a floor that every one of the six permanent stats must clear.
        val minimumIvs = criteria.minIvs
        if (minimumIvs != null && offered.lowestIv < minimumIvs) {
            return MatchEvaluation.rejected(MatchCriterion.IVS)
        }

        // 5. Reciprocal species, enforced only when *both* sides expressed a
        //    preference. If either is silent there is nothing to contradict, and
        //    the two players can sort it out in the trade GUI.
        val offering = criteria.offeringKey
        if (seekingKey != null && offering != null && seekingKey != offering) {
            return MatchEvaluation.rejected(MatchCriterion.RECIPROCAL)
        }

        return MatchEvaluation.matched(score(criteria, offered, seekingKey))
    }

    /**
     * Ranks an already-valid pairing. Two ideas drive the weights:
     *
     *  1. **Reward specificity that was actually satisfied.** A want that asked
     *     for shiny/nature/IVs and got them is a more valuable notification
     *     than a bare species want that any Pokemon would have satisfied.
     *  2. **Prefer the better Pokemon**, judged mostly by its weakest IV, since
     *     that is the number competitive players care about, with the total as
     *     a gentle tie-break.
     *
     * Scores are comparable only within a single want's candidate set.
     */
    fun score(
        criteria: WantCriteria,
        offered: PokemonSnapshot,
        seekingKey: String? = null,
    ): Int {
        var score = 0

        // Quality of the offered Pokemon: floor dominates, total tie-breaks.
        score += offered.lowestIv * 2 // 0..62
        score += offered.ivTotal / 6  // 0..31

        // Specificity that this pairing satisfied.
        if (criteria.requireShiny == true) score += SHINY_REQUEST_FULFILLED
        if (criteria.natureKey != null) score += NATURE_REQUEST_FULFILLED
        if (criteria.minIvs != null) score += IV_REQUEST_FULFILLED

        // Both sides named the same trade-back species: a genuine double match.
        if (seekingKey != null && criteria.offeringKey != null && seekingKey == criteria.offeringKey) {
            score += RECIPROCAL_AGREEMENT
        }

        return score
    }

    /**
     * Finds every listing on the opposite side that pairs with [listing].
     *
     * Results are ordered best-first: by [MatchCandidate.score] descending,
     * then oldest listing first so that waiting your turn is rewarded, then by
     * id so the ordering is fully deterministic (which is what makes it
     * testable).
     */
    fun findMatches(
        listing: Listing,
        candidates: Iterable<Listing>,
        now: Long,
    ): List<MatchCandidate> {
        if (!listing.isActiveAt(now)) return emptyList()

        val matches = ArrayList<MatchCandidate>()
        for (candidate in candidates) {
            if (candidate.side != listing.side.opposite) continue

            val want = if (listing.side == ListingSide.WANT) listing else candidate
            val have = if (listing.side == ListingSide.WANT) candidate else listing

            val evaluation = evaluate(want, have, now)
            if (evaluation.matched) {
                matches.add(MatchCandidate(want = want, have = have, score = evaluation.score))
            }
        }

        matches.sortWith(CANDIDATE_ORDER)
        return matches
    }

    /**
     * Best-first ordering. Extracted so the tests can assert on it directly.
     */
    val CANDIDATE_ORDER: Comparator<MatchCandidate> =
        compareByDescending<MatchCandidate> { it.score }
            .thenBy { maxOf(it.want.createdAt, it.have.createdAt) }
            .thenBy { it.have.id }
            .thenBy { it.want.id }

    const val SHINY_REQUEST_FULFILLED: Int = 40
    const val NATURE_REQUEST_FULFILLED: Int = 15
    const val IV_REQUEST_FULFILLED: Int = 10
    const val RECIPROCAL_AGREEMENT: Int = 20
}
