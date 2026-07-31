/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.integration

import com.cobblemon.mod.common.api.pokemon.Natures
import com.cobblemon.mod.common.api.pokemon.PokemonSpecies
import com.cobblemon.mod.common.pokemon.Nature
import com.cobblemon.mod.common.pokemon.Species
import com.tradeexchange.domain.SpeciesAliases

/**
 * Resolves player-typed species names against Cobblemon's live species registry.
 *
 * The index is keyed by [SpeciesAliases.normalize] applied to Cobblemon's own
 * `Species.name`, so we never hard-code how Cobblemon spells an identifier and
 * we inherit any species added by datapacks or other addons for free.
 *
 * Built lazily on first use and cleared on datapack reload, because species are
 * datapack-driven and are not populated until the server has loaded them.
 */
object SpeciesIndex {

    @Volatile
    private var index: Map<String, Species>? = null

    /** Drops the cache; call after a datapack reload. */
    fun invalidate() {
        index = null
    }

    private fun index(): Map<String, Species> {
        index?.let { return it }
        // Only species that Cobblemon actually implements can be owned or
        // traded, so listing anything else would be a dead end.
        val built = LinkedHashMap<String, Species>()
        for (species in PokemonSpecies.implemented) {
            built.putIfAbsent(SpeciesAliases.normalize(species.name), species)
        }
        index = built
        return built
    }

    /** Exact resolution after alias canonicalization, or `null`. */
    fun resolve(input: String): Species? = index()[SpeciesAliases.canonicalize(input)]

    /**
     * How many species are indexed. Surfaced in the admin report so an operator
     * can tell at a glance whether the registry loaded - a zero here explains
     * every "unknown species" complaint at once.
     */
    val indexedSpecies: Int
        get() = index().size

    fun isKnown(normalizedKey: String): Boolean = index().containsKey(normalizedKey)

    /** Display name for a stored key, falling back to the key itself. */
    fun displayNameFor(normalizedKey: String): String = index()[normalizedKey]?.name ?: normalizedKey

    /**
     * Command-completion candidates. Prefix matches come first because that is
     * what someone half-way through typing a name expects; a contains-match
     * tail catches "chu" -> "Pikachu".
     */
    fun suggestions(partial: String, limit: Int = 40): List<String> {
        val normalized = SpeciesAliases.normalize(partial)
        val entries = index()
        if (normalized.isEmpty()) return entries.values.take(limit).map { it.name }

        val prefixed = ArrayList<String>()
        val contained = ArrayList<String>()
        for ((key, species) in entries) {
            when {
                key.startsWith(normalized) -> prefixed.add(species.name)
                key.contains(normalized) -> contained.add(species.name)
            }
            if (prefixed.size >= limit) break
        }
        return (prefixed + contained).take(limit)
    }

    /**
     * Builds the "unknown species" hint. Regional variants are the single most
     * common reason a lookup fails, and Cobblemon models them as forms of a base
     * species rather than as species of their own, so we say so explicitly
     * instead of leaving the player guessing.
     */
    fun explainUnknown(input: String): String {
        val strippedRegional = SpeciesAliases.stripRegionalPrefix(input)
        if (strippedRegional != null) {
            val base = index()[strippedRegional]
            if (base != null) {
                return "Regional forms are not matched separately yet - try \"${base.name}\"."
            }
        }
        val nearby = suggestions(input, limit = 3)
        return if (nearby.isEmpty()) {
            "No such species."
        } else {
            "Did you mean ${nearby.joinToString(", ")}?"
        }
    }
}

/**
 * Resolves nature names, accepting either Cobblemon's identifier path
 * ("adamant") or anything that normalizes to it.
 */
object NatureIndex {

    @Volatile
    private var index: Map<String, Nature>? = null

    fun invalidate() {
        index = null
    }

    private fun index(): Map<String, Nature> {
        index?.let { return it }
        val built = LinkedHashMap<String, Nature>()
        for (nature in Natures.all()) {
            built.putIfAbsent(keyOf(nature), nature)
        }
        index = built
        return built
    }

    /** The normalized key we persist and match on, e.g. `adamant`. */
    fun keyOf(nature: Nature): String = SpeciesAliases.normalize(nature.name.path)

    /**
     * A plain, locale-independent display name.
     *
     * `Nature.displayName` is a translation *key* ("cobblemon.nature.adamant"),
     * which is right for GUIs but wrong for stored records and Discord
     * payloads, so we title-case the identifier path instead.
     */
    fun displayNameFor(nature: Nature): String = prettify(nature.name.path)

    fun displayNameFor(normalizedKey: String): String =
        index()[normalizedKey]?.let { displayNameFor(it) } ?: prettify(normalizedKey)

    fun resolve(input: String): Nature? = index()[SpeciesAliases.normalize(input)]

    fun suggestions(partial: String, limit: Int = 30): List<String> {
        val normalized = SpeciesAliases.normalize(partial)
        return index().entries
            .filter { normalized.isEmpty() || it.key.startsWith(normalized) }
            .take(limit)
            .map { displayNameFor(it.value) }
    }

    private fun prettify(raw: String): String =
        if (raw.isEmpty()) raw else raw.substring(0, 1).uppercase() + raw.substring(1)
}
