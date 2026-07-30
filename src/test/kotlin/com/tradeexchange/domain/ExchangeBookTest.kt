/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.domain

import com.tradeexchange.domain.Fixtures.ALICE
import com.tradeexchange.domain.Fixtures.BOB
import com.tradeexchange.domain.Fixtures.NOW
import com.tradeexchange.domain.Fixtures.ONE_HOUR
import com.tradeexchange.domain.Fixtures.haveListing
import com.tradeexchange.domain.Fixtures.snapshot
import com.tradeexchange.domain.Fixtures.wantListing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExchangeBookTest {

    private fun book() = ExchangeBook()

    @Test
    fun `ids are unique and lookups are case insensitive`() {
        val book = book()
        val listing = wantListing(id = book.newListingId())
        book.put(listing)

        assertNotNull(book.listing(listing.id))
        assertNotNull(book.listing(listing.id.lowercase()), "players should not have to match case")
        assertNotNull(book.listing(" ${listing.id} "), "stray whitespace should be tolerated")
    }

    @Test
    fun `generated ids avoid visually confusable characters`() {
        val book = book()
        repeat(200) {
            val id = book.newListingId()
            assertTrue(
                id.all { it in ShortIdGenerator.ALPHABET },
                "id '$id' contained a character outside the safe alphabet",
            )
            book.put(wantListing(id = id))
        }
    }

    @Test
    fun `active listings exclude expired and closed rows`() {
        val book = book()
        book.put(wantListing(id = "AAAAA"))
        book.put(wantListing(id = "BBBBB", expiresAt = NOW - 1))
        book.put(wantListing(id = "CCCCC", status = ListingStatus.CANCELLED))

        assertEquals(listOf("AAAAA"), book.activeListings(NOW).map { it.id })
    }

    @Test
    fun `active listings can be filtered by side`() {
        val book = book()
        book.put(wantListing(id = "AAAAA", player = ALICE))
        book.put(haveListing(id = "BBBBB", player = BOB))

        assertEquals(listOf("AAAAA"), book.activeListings(ListingSide.WANT, NOW).map { it.id })
        assertEquals(listOf("BBBBB"), book.activeListings(ListingSide.HAVE, NOW).map { it.id })
    }

    @Test
    fun `closing a listing is idempotent`() {
        val book = book()
        book.put(wantListing(id = "AAAAA"))

        assertNotNull(book.close("AAAAA", ListingStatus.CANCELLED))
        assertNull(book.close("AAAAA", ListingStatus.CANCELLED), "a closed listing cannot be closed again")
    }

    @Test
    fun `closing an unknown listing returns null`() {
        assertNull(book().close("ZZZZZ", ListingStatus.CANCELLED))
    }

    @Test
    fun `expiry marks due listings once`() {
        val book = book()
        book.put(wantListing(id = "AAAAA", expiresAt = NOW - 1))
        book.put(wantListing(id = "BBBBB", expiresAt = NOW + ONE_HOUR))

        val firstPass = book.expireDueListings(NOW)
        assertEquals(listOf("AAAAA"), firstPass.map { it.id })
        assertEquals(ListingStatus.EXPIRED, firstPass.single().status)

        assertTrue(
            book.expireDueListings(NOW).isEmpty(),
            "a second pass must not report the same listing again",
        )
    }

    @Test
    fun `active count per player only counts that player`() {
        val book = book()
        book.put(wantListing(id = "AAAAA", player = ALICE))
        book.put(wantListing(id = "BBBBB", player = ALICE))
        book.put(wantListing(id = "CCCCC", player = BOB))
        book.put(wantListing(id = "DDDDD", player = ALICE, status = ListingStatus.CANCELLED))

        assertEquals(2, book.activeCountFor(ALICE, NOW))
        assertEquals(1, book.activeCountFor(BOB, NOW))
    }

    @Test
    fun `listings for a pokemon uuid are found`() {
        val book = book()
        val offered = snapshot(pokemonUuid = "pokemon-1")
        book.put(haveListing(id = "AAAAA", offered = offered))
        book.put(haveListing(id = "BBBBB", offered = snapshot(pokemonUuid = "pokemon-2")))

        assertEquals(listOf("AAAAA"), book.activeListingsForPokemon("pokemon-1", NOW).map { it.id })
    }

    @Test
    fun `closed listings are not returned for a pokemon uuid`() {
        val book = book()
        book.put(
            haveListing(
                id = "AAAAA",
                offered = snapshot(pokemonUuid = "pokemon-1"),
                status = ListingStatus.FULFILLED,
            ),
        )
        assertTrue(book.activeListingsForPokemon("pokemon-1", NOW).isEmpty())
    }

    // ------------------------------------------------------- pending matches

    private fun pendingMatch(
        id: String = "MMMMM",
        want: String = "AAAAA",
        have: String = "BBBBB",
        expiresAt: Long = NOW + ONE_HOUR,
    ) = PendingMatch(
        id = id,
        wantListingId = want,
        haveListingId = have,
        wantPlayerUuid = ALICE,
        havePlayerUuid = BOB,
        createdAt = NOW,
        expiresAt = expiresAt,
    )

    @Test
    fun `closing a listing drops matches built on it`() {
        val book = book()
        book.put(wantListing(id = "AAAAA", player = ALICE))
        book.put(haveListing(id = "BBBBB", player = BOB))
        book.put(pendingMatch())

        assertEquals(1, book.activeMatches(NOW).size)
        book.close("AAAAA", ListingStatus.CANCELLED)
        assertTrue(
            book.activeMatches(NOW).isEmpty(),
            "a match whose listing was cancelled must not stay confirmable",
        )
    }

    @Test
    fun `expiring a listing drops matches built on it`() {
        val book = book()
        book.put(wantListing(id = "AAAAA", expiresAt = NOW - 1))
        book.put(haveListing(id = "BBBBB"))
        book.put(pendingMatch())

        book.expireDueListings(NOW)
        assertTrue(book.activeMatches(NOW).isEmpty())
    }

    @Test
    fun `duplicate pair detection prevents re-notifying the same pair`() {
        val book = book()
        book.put(pendingMatch(want = "AAAAA", have = "BBBBB"))

        assertTrue(book.hasActiveMatchFor("AAAAA", "BBBBB", NOW))
        assertFalse(book.hasActiveMatchFor("AAAAA", "CCCCC", NOW))
    }

    @Test
    fun `an expired match no longer blocks re-notification`() {
        val book = book()
        book.put(pendingMatch(want = "AAAAA", have = "BBBBB", expiresAt = NOW - 1))
        assertFalse(
            book.hasActiveMatchFor("AAAAA", "BBBBB", NOW),
            "once a match lapses the pair should be able to match again",
        )
    }

    @Test
    fun `matches are found for each participant`() {
        val book = book()
        book.put(pendingMatch())

        assertEquals(1, book.activeMatchesFor(ALICE, NOW).size)
        assertEquals(1, book.activeMatchesFor(BOB, NOW).size)
        assertEquals(0, book.activeMatchesFor(Fixtures.CARLA, NOW).size)
    }

    @Test
    fun `expiring matches removes them and reports once`() {
        val book = book()
        book.put(pendingMatch(expiresAt = NOW - 1))

        assertEquals(1, book.expireDueMatches(NOW).size)
        assertTrue(book.expireDueMatches(NOW).isEmpty())
        assertTrue(book.allMatches().isEmpty())
    }

    // -------------------------------------------------------------- pruning

    @Test
    fun `pruning only removes closed listings past the retention window`() {
        val book = book()
        val retention = 24 * ONE_HOUR
        // Closed long ago: removable.
        book.put(wantListing(id = "AAAAA", expiresAt = NOW - retention - 1, status = ListingStatus.CANCELLED))
        // Closed recently: kept, so the owner can still see what happened.
        book.put(wantListing(id = "BBBBB", expiresAt = NOW - 1, status = ListingStatus.CANCELLED))
        // Still open: never pruned.
        book.put(wantListing(id = "CCCCC", expiresAt = NOW + ONE_HOUR))

        assertEquals(1, book.pruneClosedListings(NOW, retention))
        assertEquals(setOf("BBBBB", "CCCCC"), book.allListings().map { it.id }.toSet())
    }

    // ------------------------------------------------------------- revisions

    @Test
    fun `revision advances on mutation so saves can be skipped`() {
        val book = book()
        val start = book.revision

        book.put(wantListing(id = "AAAAA"))
        val afterPut = book.revision
        assertTrue(afterPut > start)

        book.close("AAAAA", ListingStatus.CANCELLED)
        assertTrue(book.revision > afterPut)
    }

    @Test
    fun `a no-op expiry pass does not advance the revision`() {
        val book = book()
        book.put(wantListing(id = "AAAAA", expiresAt = NOW + ONE_HOUR))
        val revision = book.revision

        book.expireDueListings(NOW)
        assertEquals(revision, book.revision, "clean ticks should not force a disk write")
    }

    // --------------------------------------------------------------- summary

    @Test
    fun `summary counts each category`() {
        val book = book()
        book.put(wantListing(id = "AAAAA", player = ALICE))
        book.put(haveListing(id = "BBBBB", player = BOB))
        book.put(wantListing(id = "CCCCC", player = ALICE, status = ListingStatus.CANCELLED))
        book.put(pendingMatch(want = "AAAAA", have = "BBBBB"))

        val summary = book.summary(NOW)
        assertEquals(1, summary.activeWants)
        assertEquals(1, summary.activeHaves)
        assertEquals(1, summary.pendingMatches)
        assertEquals(1, summary.closedListings)
        assertEquals(3, summary.totalTracked)
    }

    // ---------------------------------------------------------------- restore

    @Test
    fun `restore replaces existing contents`() {
        val book = book()
        book.put(wantListing(id = "AAAAA"))
        book.restore(listOf(wantListing(id = "ZZZZZ")), emptyList())

        assertNull(book.listing("AAAAA"))
        assertNotNull(book.listing("ZZZZZ"))
    }
}
