/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpeciesAliasesTest {

    @Test
    fun `normalization is case and whitespace insensitive`() {
        assertEquals("pikachu", SpeciesAliases.normalize("Pikachu"))
        assertEquals("pikachu", SpeciesAliases.normalize("  PIKACHU  "))
        assertEquals("tapukoko", SpeciesAliases.normalize("Tapu Koko"))
    }

    @Test
    fun `normalization strips punctuation`() {
        assertEquals("mrmime", SpeciesAliases.normalize("Mr. Mime"))
        assertEquals("farfetchd", SpeciesAliases.normalize("Farfetch'd"))
        assertEquals("hooh", SpeciesAliases.normalize("Ho-Oh"))
        assertEquals("typenull", SpeciesAliases.normalize("Type: Null"))
        assertEquals("porygonz", SpeciesAliases.normalize("Porygon-Z"))
        assertEquals("jangmoo", SpeciesAliases.normalize("Jangmo-o"))
    }

    @Test
    fun `normalization folds diacritics`() {
        // Flabebe is the case that breaks naive "strip non-ASCII" implementations:
        // dropping the accented letters entirely would give "flabb".
        assertEquals("flabebe", SpeciesAliases.normalize("Flabébé"))
        assertEquals(
            SpeciesAliases.normalize("Flabébé"),
            SpeciesAliases.normalize("flabebe"),
            "a player typing plain ASCII must match the accented species name",
        )
    }

    @Test
    fun `gender symbols are preserved as letters`() {
        assertEquals("nidoranf", SpeciesAliases.normalize("Nidoran♀"))
        assertEquals("nidoranm", SpeciesAliases.normalize("Nidoran♂"))
        assertNotEquals(
            SpeciesAliases.normalize("Nidoran♀"),
            SpeciesAliases.normalize("Nidoran♂"),
            "the two Nidoran must stay distinct",
        )
    }

    @Test
    fun `hyphenated and underscored identifiers collapse to the same key`() {
        val expected = SpeciesAliases.normalize("Nidoran♀")
        assertEquals(expected, SpeciesAliases.normalize("nidoran-f"))
        assertEquals(expected, SpeciesAliases.normalize("nidoran_f"))
        assertEquals(expected, SpeciesAliases.normalize("NidoranF"))
    }

    @Test
    fun `empty input normalizes to empty`() {
        assertEquals("", SpeciesAliases.normalize(""))
        assertEquals("", SpeciesAliases.normalize("   "))
        assertEquals("", SpeciesAliases.normalize("!!!"))
    }

    @Test
    fun `community shorthands resolve`() {
        assertEquals("charizard", SpeciesAliases.canonicalize("zard"))
        assertEquals("tyranitar", SpeciesAliases.canonicalize("ttar"))
        assertEquals("garchomp", SpeciesAliases.canonicalize("chomp"))
        assertEquals("tapukoko", SpeciesAliases.canonicalize("koko"))
    }

    @Test
    fun `common misspellings resolve`() {
        assertEquals("charizard", SpeciesAliases.canonicalize("charzard"))
        assertEquals("hydreigon", SpeciesAliases.canonicalize("hydregion"))
        assertEquals("gardevoir", SpeciesAliases.canonicalize("gardevior"))
        assertEquals("eevee", SpeciesAliases.canonicalize("evee"))
    }

    @Test
    fun `aliases are case insensitive`() {
        assertEquals("charizard", SpeciesAliases.canonicalize("ZARD"))
        assertEquals("charizard", SpeciesAliases.canonicalize("  Zard "))
    }

    @Test
    fun `unknown names pass through normalized`() {
        // Validation against Cobblemon's registry happens later; the alias table
        // must never invent a substitution.
        assertEquals("notapokemon", SpeciesAliases.canonicalize("Not A Pokemon"))
    }

    @Test
    fun `already-correct names are unchanged`() {
        assertEquals("charizard", SpeciesAliases.canonicalize("Charizard"))
        assertEquals("gardevoir", SpeciesAliases.canonicalize("Gardevoir"))
    }

    @Test
    fun `no alias maps onto another alias`() {
        // A two-hop alias would silently depend on resolution order.
        val values = listOf("zard", "ttar", "chomp", "koko", "charzard", "hydregion")
            .map { SpeciesAliases.canonicalize(it) }
        values.forEach { canonical ->
            assertEquals(
                canonical,
                SpeciesAliases.canonicalize(canonical),
                "canonicalizing '$canonical' again should be a no-op",
            )
        }
    }

    @Test
    fun `regional prefixes are detected`() {
        assertEquals("vulpix", SpeciesAliases.stripRegionalPrefix("Alolan Vulpix"))
        assertEquals("ponyta", SpeciesAliases.stripRegionalPrefix("galarian ponyta"))
        assertEquals("growlithe", SpeciesAliases.stripRegionalPrefix("Hisuian Growlithe"))
        assertEquals("wooper", SpeciesAliases.stripRegionalPrefix("paldean wooper"))
    }

    @Test
    fun `non-regional names have no prefix`() {
        assertNull(SpeciesAliases.stripRegionalPrefix("Pikachu"))
        assertNull(SpeciesAliases.stripRegionalPrefix("Gardevoir"))
    }

    @Test
    fun `a bare prefix is not treated as a species`() {
        // "alolan" on its own leaves nothing behind, so it must not report a match.
        assertNull(SpeciesAliases.stripRegionalPrefix("Alolan"))
    }

    @Test
    fun `alias table is non-empty`() {
        assertTrue(SpeciesAliases.aliasCount > 0)
    }
}
