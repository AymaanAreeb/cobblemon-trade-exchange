/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.domain

/** Which side of the book a listing sits on. */
enum class ListingSide {
    /** "I am looking for ..." - a set of [WantCriteria]. */
    WANT,

    /** "I am offering ..." - a concrete, ownership-verified [PokemonSnapshot]. */
    HAVE,
    ;

    val opposite: ListingSide
        get() = if (this == WANT) HAVE else WANT
}

enum class ListingStatus {
    ACTIVE,

    /** Cancelled by the owner, or removed by an admin. */
    CANCELLED,

    /** Passed its expiry window without being traded. */
    EXPIRED,

    /** The referenced Pokemon was traded away, released, or otherwise left the owner. */
    FULFILLED,

    /**
     * The referenced Pokemon failed re-validation (no longer owned, or no
     * longer tradeable). Kept distinct from [FULFILLED] so the admin report
     * can distinguish "traded" from "listing went stale".
     */
    INVALIDATED,
    ;

    val isOpen: Boolean
        get() = this == ACTIVE
}

/**
 * An immutable, point-in-time copy of the tradeable facts about a real
 * Pokemon. Produced only from a Pokemon the lister demonstrably owns.
 *
 * [pokemonUuid] is the anti-scam anchor: a HAVE listing always points at a
 * specific entity, never at free text, so it can be re-validated at
 * confirmation time.
 */
data class PokemonSnapshot(
    val pokemonUuid: String,
    /** Normalized species key, see [SpeciesAliases.normalize]. */
    val speciesKey: String,
    /** Species name as Cobblemon spells it, for display. */
    val speciesName: String,
    val shiny: Boolean,
    /** Normalized nature key, or `null` if the nature could not be read. */
    val natureKey: String?,
    /** Nature name for display, or `null`. */
    val natureName: String?,
    val ivs: Map<StatId, Int>,
    val level: Int,
    /** Player-set nickname, if any. Shown so the recipient can identify it in the trade GUI. */
    val nickname: String? = null,
    val gender: String? = null,
) {
    fun iv(stat: StatId): Int = ivs[stat] ?: 0

    /** The lowest of the six IVs - the number players mean by "min IVs". */
    val lowestIv: Int
        get() = StatId.entries.minOf { iv(it) }

    val ivTotal: Int
        get() = StatId.entries.sumOf { iv(it) }

    /** Renders IVs in the conventional HP/Atk/Def/SpA/SpD/Spe order. */
    fun ivSpread(): String = StatId.entries.joinToString("/") { iv(it).toString() }
}

/**
 * What a player is looking for. Every optional field means "don't care" when
 * `null`, which keeps the match rules in [MatchEngine] simple and total.
 */
data class WantCriteria(
    val speciesKey: String,
    val speciesName: String,
    /** `true` = must be shiny, `false` = must NOT be shiny, `null` = don't care. */
    val requireShiny: Boolean? = null,
    /**
     * Minimum IV that **every** permanent stat must meet or exceed.
     * `null` = don't care. See README for why this is a floor across all six
     * stats rather than a total.
     */
    val minIvs: Int? = null,
    /** Normalized nature key that is required, or `null` for don't care. */
    val natureKey: String? = null,
    val natureName: String? = null,
    /**
     * Normalized species key of what this player intends to give in return.
     * Purely informational unless the HAVE side also stated what it is
     * seeking, in which case the two must agree - see [MatchEngine].
     */
    val offeringKey: String? = null,
    val offeringName: String? = null,
) {
    init {
        require(minIvs == null || minIvs in 0..StatId.MAX_IV) {
            "minIvs must be within 0..${StatId.MAX_IV}, got $minIvs"
        }
    }

    /** True when this want states no constraints beyond the species. */
    val isSpeciesOnly: Boolean
        get() = requireShiny == null && minIvs == null && natureKey == null
}

/**
 * One row of the exchange book.
 *
 * A listing is either a WANT (carrying [criteria]) or a HAVE (carrying
 * [offered]); the [init] block enforces that invariant so no other code has to.
 */
data class Listing(
    val id: String,
    val playerUuid: String,
    val playerName: String,
    val side: ListingSide,
    val createdAt: Long,
    val expiresAt: Long,
    val status: ListingStatus = ListingStatus.ACTIVE,
    /** Present exactly when [side] is [ListingSide.WANT]. */
    val criteria: WantCriteria? = null,
    /** Present exactly when [side] is [ListingSide.HAVE]. */
    val offered: PokemonSnapshot? = null,
    /**
     * Human-readable location the Pokemon was in when listed, e.g. `party:2`
     * or `pc:1:14`. Advisory only - ownership is re-checked by UUID, because
     * the player may reorganise their boxes after listing.
     */
    val storageReference: String? = null,
    /**
     * HAVE side only: normalized species key this player wants in return.
     * `null` = open to offers.
     */
    val seekingKey: String? = null,
    val seekingName: String? = null,
) {
    init {
        require(id.isNotBlank()) { "listing id must not be blank" }
        when (side) {
            ListingSide.WANT -> {
                require(criteria != null) { "WANT listing $id must carry criteria" }
                require(offered == null) { "WANT listing $id must not carry an offered Pokemon" }
            }
            ListingSide.HAVE -> {
                require(offered != null) { "HAVE listing $id must carry an offered Pokemon" }
                require(criteria == null) { "HAVE listing $id must not carry want criteria" }
            }
        }
    }

    /** The species this listing is about, whichever side it is on. */
    val speciesKey: String
        get() = criteria?.speciesKey ?: offered!!.speciesKey

    val speciesName: String
        get() = criteria?.speciesName ?: offered!!.speciesName

    fun isActiveAt(now: Long): Boolean = status.isOpen && now < expiresAt

    fun isExpiredAt(now: Long): Boolean = status.isOpen && now >= expiresAt

    fun withStatus(newStatus: ListingStatus): Listing = copy(status = newStatus)
}
