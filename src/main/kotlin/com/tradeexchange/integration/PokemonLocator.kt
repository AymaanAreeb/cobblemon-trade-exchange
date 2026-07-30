/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.integration

import com.cobblemon.mod.common.api.storage.party.PartyPosition
import com.cobblemon.mod.common.api.storage.pc.PCPosition
import com.cobblemon.mod.common.api.storage.pc.POKEMON_PER_BOX
import com.cobblemon.mod.common.pokemon.Pokemon
import com.cobblemon.mod.common.util.party
import com.cobblemon.mod.common.util.pc
import com.tradeexchange.domain.PokemonSnapshot
import com.tradeexchange.domain.SpeciesAliases
import com.tradeexchange.domain.StatId
import net.minecraft.server.level.ServerPlayer
import java.util.UUID

/** Where a Pokemon was found, and how to describe that spot to a player. */
data class PokemonLocation(
    val pokemon: Pokemon,
    /** Stable machine form, e.g. `party:2` or `pc:1:14`. */
    val reference: String,
    /** Human form, e.g. `party slot 2` or `PC box 1, slot 14`. */
    val description: String,
    val inParty: Boolean,
)

/** Why a Pokemon reference could not be turned into a listable Pokemon. */
enum class LocateFailure {
    MALFORMED_REFERENCE,
    EMPTY_SLOT,
    OUT_OF_RANGE,
    NOT_OWNED,

    /** Cobblemon's own per-Pokemon trade lock is set. */
    NOT_TRADEABLE,

    /** The server has PC listings disabled. */
    PC_LISTINGS_DISABLED,
}

sealed interface LocateResult {
    data class Found(val location: PokemonLocation) : LocateResult
    data class Failed(val reason: LocateFailure, val detail: String? = null) : LocateResult
}

/**
 * Finds and re-validates the Pokemon behind a listing.
 *
 * This is the anti-scam core of the addon. A HAVE listing never stores a
 * player's *claim* about a Pokemon - it stores the entity's UUID, and every
 * path back to that Pokemon goes through here. Consequently:
 *
 *  - you cannot list a Pokemon you do not own, and
 *  - a listing whose Pokemon has since been traded, released or otherwise moved
 *    out of your stores stops validating, which is what lets the match
 *    confirmation step auto-cancel it instead of wasting the other player's time.
 *
 * Party *and* PC are searched. Cobblemon's own trade GUI can only exchange
 * Pokemon that are in the party, so [PokemonLocation.inParty] is surfaced and
 * the confirmation flow asks the owner to move a PC Pokemon into their party
 * before trading, rather than silently failing later.
 */
object PokemonLocator {

    /** Cobblemon fixes the party at six slots (`PartyStore.slots`). */
    private const val PARTY_SLOTS = 6

    /**
     * Resolves a reference typed by a player. Accepted forms:
     *  - `3` or `party:3`  - party slot, 1-based as shown in game
     *  - `pc:2:15`         - PC box 2, slot 15, both 1-based
     *  - a Pokemon UUID    - searched across party and PC
     */
    fun locate(player: ServerPlayer, rawReference: String, allowPc: Boolean): LocateResult {
        val reference = rawReference.trim()
        if (reference.isEmpty()) return LocateResult.Failed(LocateFailure.MALFORMED_REFERENCE)

        val lower = reference.lowercase()

        // Full UUID form.
        runCatching { UUID.fromString(reference) }.getOrNull()?.let { uuid ->
            val found = findByUuid(player, uuid)
                ?: return LocateResult.Failed(LocateFailure.NOT_OWNED)
            return verify(found, allowPc)
        }

        // pc:<box>:<slot>
        if (lower.startsWith("pc:")) {
            if (!allowPc) return LocateResult.Failed(LocateFailure.PC_LISTINGS_DISABLED)
            val parts = lower.removePrefix("pc:").split(":")
            if (parts.size != 2) {
                return LocateResult.Failed(
                    LocateFailure.MALFORMED_REFERENCE,
                    "PC references look like pc:<box>:<slot>, for example pc:1:14",
                )
            }
            val box = parts[0].toIntOrNull() ?: return LocateResult.Failed(LocateFailure.MALFORMED_REFERENCE)
            val slot = parts[1].toIntOrNull() ?: return LocateResult.Failed(LocateFailure.MALFORMED_REFERENCE)
            return locatePc(player, box, slot, allowPc)
        }

        // party:<slot> or a bare slot number
        val partySlot = if (lower.startsWith("party:")) {
            lower.removePrefix("party:").toIntOrNull()
        } else {
            lower.toIntOrNull()
        } ?: return LocateResult.Failed(
            LocateFailure.MALFORMED_REFERENCE,
            "Use a party slot (1-6), pc:<box>:<slot>, or a Pokemon UUID",
        )

        return locateParty(player, partySlot, allowPc)
    }

    /** Party slot, 1-based as the player sees it. */
    fun locateParty(player: ServerPlayer, oneBasedSlot: Int, allowPc: Boolean = true): LocateResult {
        if (oneBasedSlot !in 1..PARTY_SLOTS) {
            return LocateResult.Failed(LocateFailure.OUT_OF_RANGE, "Party slots are 1-$PARTY_SLOTS")
        }
        val position = PartyPosition(oneBasedSlot - 1)
        val pokemon = player.party()[position]
            ?: return LocateResult.Failed(LocateFailure.EMPTY_SLOT, "Party slot $oneBasedSlot is empty")

        return verify(
            PokemonLocation(
                pokemon = pokemon,
                reference = "party:$oneBasedSlot",
                description = "party slot $oneBasedSlot",
                inParty = true,
            ),
            allowPc,
        )
    }

    /** PC box and slot, both 1-based as the player sees them. */
    fun locatePc(player: ServerPlayer, oneBasedBox: Int, oneBasedSlot: Int, allowPc: Boolean): LocateResult {
        val pc = player.pc()
        if (oneBasedBox !in 1..pc.boxes.size) {
            return LocateResult.Failed(LocateFailure.OUT_OF_RANGE, "Your PC has ${pc.boxes.size} boxes")
        }
        if (oneBasedSlot !in 1..POKEMON_PER_BOX) {
            return LocateResult.Failed(LocateFailure.OUT_OF_RANGE, "PC slots are 1-$POKEMON_PER_BOX")
        }

        val position = PCPosition(oneBasedBox - 1, oneBasedSlot - 1)
        val pokemon = pc[position]
            ?: return LocateResult.Failed(
                LocateFailure.EMPTY_SLOT,
                "PC box $oneBasedBox slot $oneBasedSlot is empty",
            )

        return verify(
            PokemonLocation(
                pokemon = pokemon,
                reference = "pc:$oneBasedBox:$oneBasedSlot",
                description = "PC box $oneBasedBox, slot $oneBasedSlot",
                inParty = false,
            ),
            allowPc,
        )
    }

    /**
     * The re-validation entry point used at match-confirmation time.
     *
     * Searches by UUID rather than by the stored slot reference on purpose: a
     * player may reorganise their boxes between listing and trading, and that is
     * not a reason to void a legitimate listing.
     */
    fun findByUuid(player: ServerPlayer, pokemonUuid: UUID): PokemonLocation? {
        val party = player.party()
        for (slot in 0 until PARTY_SLOTS) {
            val pokemon = party[PartyPosition(slot)] ?: continue
            if (pokemon.uuid == pokemonUuid) {
                return PokemonLocation(
                    pokemon = pokemon,
                    reference = "party:${slot + 1}",
                    description = "party slot ${slot + 1}",
                    inParty = true,
                )
            }
        }

        val pc = player.pc()
        for ((boxIndex, box) in pc.boxes.withIndex()) {
            for (slot in 0 until POKEMON_PER_BOX) {
                val pokemon = box[slot] ?: continue
                if (pokemon.uuid == pokemonUuid) {
                    return PokemonLocation(
                        pokemon = pokemon,
                        reference = "pc:${boxIndex + 1}:${slot + 1}",
                        description = "PC box ${boxIndex + 1}, slot ${slot + 1}",
                        inParty = false,
                    )
                }
            }
        }
        return null
    }

    /** Convenience wrapper for re-validation that returns a [LocateResult]. */
    fun revalidate(player: ServerPlayer, pokemonUuid: UUID, allowPc: Boolean): LocateResult {
        val found = findByUuid(player, pokemonUuid) ?: return LocateResult.Failed(LocateFailure.NOT_OWNED)
        return verify(found, allowPc)
    }

    /**
     * Everything a listing candidate must satisfy: the lister owns it, and
     * Cobblemon considers it tradeable.
     */
    private fun verify(location: PokemonLocation, allowPc: Boolean): LocateResult {
        if (!location.inParty && !allowPc) {
            return LocateResult.Failed(LocateFailure.PC_LISTINGS_DISABLED)
        }
        // Cobblemon's own per-Pokemon lock. Honouring it means an admin or a
        // datapack that marks something untradeable is respected here too.
        if (!location.pokemon.tradeable) {
            return LocateResult.Failed(LocateFailure.NOT_TRADEABLE)
        }
        return LocateResult.Found(location)
    }

    /** Every listable Pokemon a player holds, party first. Used for command completion. */
    fun listAll(player: ServerPlayer, includePc: Boolean): List<PokemonLocation> {
        val found = ArrayList<PokemonLocation>()

        val party = player.party()
        for (slot in 0 until PARTY_SLOTS) {
            val pokemon = party[PartyPosition(slot)] ?: continue
            found.add(
                PokemonLocation(
                    pokemon = pokemon,
                    reference = "party:${slot + 1}",
                    description = "party slot ${slot + 1}",
                    inParty = true,
                ),
            )
        }

        if (includePc) {
            val pc = player.pc()
            for ((boxIndex, box) in pc.boxes.withIndex()) {
                for (slot in 0 until POKEMON_PER_BOX) {
                    val pokemon = box[slot] ?: continue
                    found.add(
                        PokemonLocation(
                            pokemon = pokemon,
                            reference = "pc:${boxIndex + 1}:${slot + 1}",
                            description = "PC box ${boxIndex + 1}, slot ${slot + 1}",
                            inParty = false,
                        ),
                    )
                }
            }
        }
        return found
    }
}

/**
 * Translates a live Cobblemon [Pokemon] into the immutable, game-free
 * [PokemonSnapshot] the matching engine works with.
 *
 * This is the only place the two type systems meet, which is what keeps
 * `com.tradeexchange.domain` unit-testable without a Minecraft harness.
 */
fun Pokemon.toSnapshot(): PokemonSnapshot {
    val nature = this.nature
    return PokemonSnapshot(
        pokemonUuid = this.uuid.toString(),
        speciesKey = SpeciesAliases.normalize(this.species.name),
        speciesName = this.species.name,
        shiny = this.shiny,
        natureKey = NatureIndex.keyOf(nature),
        natureName = NatureIndex.displayNameFor(nature),
        ivs = StatId.entries.associateWith { stat -> this.ivs[stat.toCobblemonStat()] ?: 0 },
        level = this.level,
        // Nicknames are stored flattened: they are only ever shown back to
        // players so they can pick the right Pokemon out of the trade GUI.
        nickname = this.nickname?.string?.takeIf { it.isNotBlank() },
        gender = this.gender.name,
    )
}

/** Maps our game-free [StatId] onto Cobblemon's `Stats` enum. */
fun StatId.toCobblemonStat(): com.cobblemon.mod.common.api.pokemon.stats.Stats = when (this) {
    StatId.HP -> com.cobblemon.mod.common.api.pokemon.stats.Stats.HP
    StatId.ATTACK -> com.cobblemon.mod.common.api.pokemon.stats.Stats.ATTACK
    StatId.DEFENCE -> com.cobblemon.mod.common.api.pokemon.stats.Stats.DEFENCE
    StatId.SPECIAL_ATTACK -> com.cobblemon.mod.common.api.pokemon.stats.Stats.SPECIAL_ATTACK
    StatId.SPECIAL_DEFENCE -> com.cobblemon.mod.common.api.pokemon.stats.Stats.SPECIAL_DEFENCE
    StatId.SPEED -> com.cobblemon.mod.common.api.pokemon.stats.Stats.SPEED
}
