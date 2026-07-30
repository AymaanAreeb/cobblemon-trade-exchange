/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.domain

/**
 * Test fixtures.
 *
 * These exist because the domain model is intentionally strict - a [Listing]
 * validates its own side invariants - and spelling that out in every test would
 * bury the rule under construction noise.
 */
object Fixtures {

    const val NOW: Long = 1_700_000_000_000L
    const val ONE_HOUR: Long = 3_600_000L

    const val ALICE: String = "11111111-1111-1111-1111-111111111111"
    const val BOB: String = "22222222-2222-2222-2222-222222222222"
    const val CARLA: String = "33333333-3333-3333-3333-333333333333"

    /** Uniform IV spread, the common case in tests. */
    fun ivs(value: Int): Map<StatId, Int> = StatId.entries.associateWith { value }

    /** IV spread with named exceptions, e.g. `ivs(31, StatId.SPEED to 4)`. */
    fun ivs(base: Int, vararg overrides: Pair<StatId, Int>): Map<StatId, Int> =
        ivs(base) + overrides.toMap()

    fun snapshot(
        species: String = "Gardevoir",
        shiny: Boolean = false,
        nature: String? = "modest",
        ivs: Map<StatId, Int> = ivs(20),
        level: Int = 50,
        pokemonUuid: String = "aaaaaaaa-0000-0000-0000-000000000001",
        nickname: String? = null,
    ): PokemonSnapshot = PokemonSnapshot(
        pokemonUuid = pokemonUuid,
        speciesKey = SpeciesAliases.normalize(species),
        speciesName = species,
        shiny = shiny,
        natureKey = nature?.let { SpeciesAliases.normalize(it) },
        natureName = nature?.replaceFirstChar { it.uppercase() },
        ivs = ivs,
        level = level,
        nickname = nickname,
    )

    fun criteria(
        species: String = "Gardevoir",
        requireShiny: Boolean? = null,
        minIvs: Int? = null,
        nature: String? = null,
        offering: String? = null,
    ): WantCriteria = WantCriteria(
        speciesKey = SpeciesAliases.normalize(species),
        speciesName = species,
        requireShiny = requireShiny,
        minIvs = minIvs,
        natureKey = nature?.let { SpeciesAliases.normalize(it) },
        natureName = nature?.replaceFirstChar { it.uppercase() },
        offeringKey = offering?.let { SpeciesAliases.normalize(it) },
        offeringName = offering,
    )

    fun wantListing(
        id: String = "WANT1",
        player: String = ALICE,
        criteria: WantCriteria = criteria(),
        createdAt: Long = NOW,
        expiresAt: Long = NOW + ONE_HOUR,
        status: ListingStatus = ListingStatus.ACTIVE,
    ): Listing = Listing(
        id = id,
        playerUuid = player,
        playerName = "player-${player.take(4)}",
        side = ListingSide.WANT,
        createdAt = createdAt,
        expiresAt = expiresAt,
        status = status,
        criteria = criteria,
    )

    fun haveListing(
        id: String = "HAVE1",
        player: String = BOB,
        offered: PokemonSnapshot = snapshot(),
        seeking: String? = null,
        createdAt: Long = NOW,
        expiresAt: Long = NOW + ONE_HOUR,
        status: ListingStatus = ListingStatus.ACTIVE,
    ): Listing = Listing(
        id = id,
        playerUuid = player,
        playerName = "player-${player.take(4)}",
        side = ListingSide.HAVE,
        createdAt = createdAt,
        expiresAt = expiresAt,
        status = status,
        offered = offered,
        storageReference = "party:1",
        seekingKey = seeking?.let { SpeciesAliases.normalize(it) },
        seekingName = seeking,
    )
}
