/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.domain

import com.tradeexchange.domain.Fixtures.ALICE
import com.tradeexchange.domain.Fixtures.NOW
import com.tradeexchange.domain.Fixtures.ONE_HOUR
import com.tradeexchange.domain.Fixtures.ivs
import com.tradeexchange.domain.Fixtures.snapshot
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ListingInvariantsTest {

    @Test
    fun `a want listing must carry criteria`() {
        assertFailsWith<IllegalArgumentException> {
            Listing(
                id = "AAAAA",
                playerUuid = ALICE,
                playerName = "alice",
                side = ListingSide.WANT,
                createdAt = NOW,
                expiresAt = NOW + ONE_HOUR,
                criteria = null,
            )
        }
    }

    @Test
    fun `a have listing must carry an offered pokemon`() {
        assertFailsWith<IllegalArgumentException> {
            Listing(
                id = "AAAAA",
                playerUuid = ALICE,
                playerName = "alice",
                side = ListingSide.HAVE,
                createdAt = NOW,
                expiresAt = NOW + ONE_HOUR,
                offered = null,
            )
        }
    }

    @Test
    fun `a listing cannot carry both sides of the book`() {
        assertFailsWith<IllegalArgumentException> {
            Listing(
                id = "AAAAA",
                playerUuid = ALICE,
                playerName = "alice",
                side = ListingSide.WANT,
                createdAt = NOW,
                expiresAt = NOW + ONE_HOUR,
                criteria = Fixtures.criteria(),
                offered = snapshot(),
            )
        }
    }

    @Test
    fun `blank ids are rejected`() {
        assertFailsWith<IllegalArgumentException> { Fixtures.wantListing(id = "  ") }
    }

    @Test
    fun `iv floors outside the legal range are rejected`() {
        assertFailsWith<IllegalArgumentException> { Fixtures.criteria(minIvs = 32) }
        assertFailsWith<IllegalArgumentException> { Fixtures.criteria(minIvs = -1) }
    }

    @Test
    fun `species accessor works on both sides`() {
        assertEquals("Gardevoir", Fixtures.wantListing().speciesName)
        assertEquals("Gardevoir", Fixtures.haveListing().speciesName)
    }

    @Test
    fun `expiry boundary is exclusive at the expiry instant`() {
        val listing = Fixtures.wantListing(expiresAt = NOW)
        assertFalse(listing.isActiveAt(NOW), "a listing is done the moment it expires")
        assertTrue(listing.isActiveAt(NOW - 1))
        assertTrue(listing.isExpiredAt(NOW))
    }

    @Test
    fun `a closed listing is never reported as expired again`() {
        val listing = Fixtures.wantListing(expiresAt = NOW - 1, status = ListingStatus.CANCELLED)
        assertFalse(listing.isExpiredAt(NOW))
        assertFalse(listing.isActiveAt(NOW))
    }

    @Test
    fun `sides are each other's opposite`() {
        assertSame(ListingSide.HAVE, ListingSide.WANT.opposite)
        assertSame(ListingSide.WANT, ListingSide.HAVE.opposite)
    }

    @Test
    fun `only active status counts as open`() {
        assertTrue(ListingStatus.ACTIVE.isOpen)
        ListingStatus.entries.filter { it != ListingStatus.ACTIVE }.forEach {
            assertFalse(it.isOpen, "$it should not be open")
        }
    }
}

class PokemonSnapshotTest {

    @Test
    fun `iv helpers read the spread`() {
        val pokemon = snapshot(ivs = ivs(31, StatId.SPEED to 4))
        assertEquals(4, pokemon.lowestIv)
        assertEquals(31 * 5 + 4, pokemon.ivTotal)
        assertEquals(4, pokemon.iv(StatId.SPEED))
        assertEquals(31, pokemon.iv(StatId.HP))
    }

    @Test
    fun `missing ivs read as zero rather than throwing`() {
        // A hand-edited or older save could be missing a stat; that should
        // degrade to a bad match, not crash the tick loop.
        val pokemon = snapshot(ivs = mapOf(StatId.HP to 31))
        assertEquals(0, pokemon.iv(StatId.SPEED))
        assertEquals(0, pokemon.lowestIv)
        assertEquals(31, pokemon.ivTotal)
    }

    @Test
    fun `iv spread renders in the conventional order`() {
        val pokemon = snapshot(
            ivs = mapOf(
                StatId.HP to 1,
                StatId.ATTACK to 2,
                StatId.DEFENCE to 3,
                StatId.SPECIAL_ATTACK to 4,
                StatId.SPECIAL_DEFENCE to 5,
                StatId.SPEED to 6,
            ),
        )
        assertEquals("1/2/3/4/5/6", pokemon.ivSpread())
    }

    @Test
    fun `stat input parsing accepts common spellings`() {
        assertEquals(StatId.SPECIAL_ATTACK, StatId.fromInput("spa"))
        assertEquals(StatId.SPECIAL_ATTACK, StatId.fromInput("SpAtk"))
        assertEquals(StatId.DEFENCE, StatId.fromInput("defense"))
        assertEquals(StatId.DEFENCE, StatId.fromInput("defence"))
        assertEquals(StatId.SPEED, StatId.fromInput("SPEED"))
        assertNull(StatId.fromInput("nonsense"))
        assertNull(StatId.fromInput(""))
    }
}

class ShortIdGeneratorTest {

    @Test
    fun `ids use the safe alphabet and requested length`() {
        val generator = ShortIdGenerator(Random(42))
        repeat(100) {
            val id = generator.generate { false }
            assertEquals(ShortIdGenerator.DEFAULT_LENGTH, id.length)
            assertTrue(id.all { character -> character in ShortIdGenerator.ALPHABET })
        }
    }

    @Test
    fun `confusable characters are excluded`() {
        // O/0, I/1/L and U are the characters people mistype when reading an id
        // out of chat or a screenshot.
        listOf('O', '0', 'I', '1', 'L', 'U').forEach { character ->
            assertFalse(
                character in ShortIdGenerator.ALPHABET,
                "'$character' is too easily confused to appear in an id",
            )
        }
    }

    @Test
    fun `generation widens rather than spinning forever when the space is full`() {
        // Pathological collision function: nothing of the base length is ever
        // free, so the generator must grow the id instead of looping forever.
        val generator = ShortIdGenerator(Random(7), length = 3)
        val id = generator.generate { candidate -> candidate.length <= 3 }
        assertTrue(id.length > 3, "expected the generator to widen, got '$id'")
    }

    @Test
    fun `normalization makes ids case and whitespace insensitive`() {
        assertEquals("A3F7K", ShortIdGenerator.normalize(" a3f7k "))
        assertEquals("A3F7K", ShortIdGenerator.normalize("A3F7K"))
    }

    @Test
    fun `length below three is rejected`() {
        assertFailsWith<IllegalArgumentException> { ShortIdGenerator(length = 2) }
    }
}

class ReputationLedgerTest {

    @Test
    fun `completed trades accumulate`() {
        val ledger = ReputationLedger()
        ledger.recordCompletedTrade(ALICE, "alice", NOW)
        ledger.recordCompletedTrade(ALICE, "alice", NOW + 1)

        assertEquals(2, ledger.completedTrades(ALICE))
        assertEquals(NOW + 1, ledger.record(ALICE)?.lastTradeAt)
    }

    @Test
    fun `unknown players report zero rather than null`() {
        assertEquals(0, ReputationLedger().completedTrades(ALICE))
    }

    @Test
    fun `a renamed player keeps their count`() {
        val ledger = ReputationLedger()
        ledger.recordCompletedTrade(ALICE, "old-name", NOW)
        ledger.recordCompletedTrade(ALICE, "new-name", NOW + 1)

        assertEquals(2, ledger.completedTrades(ALICE))
        assertEquals("new-name", ledger.record(ALICE)?.playerName)
    }

    @Test
    fun `the anti-scam reminder fires exactly once`() {
        val ledger = ReputationLedger()
        assertTrue(ledger.markAntiScamReminderSeen(ALICE, "alice"), "first call should report a first time")
        assertFalse(ledger.markAntiScamReminderSeen(ALICE, "alice"), "veterans should not be lectured again")
        assertTrue(ledger.hasSeenAntiScamReminder(ALICE))
    }

    @Test
    fun `marking the reminder does not invent a trade`() {
        val ledger = ReputationLedger()
        ledger.markAntiScamReminderSeen(ALICE, "alice")
        assertEquals(0, ledger.completedTrades(ALICE))
    }

    @Test
    fun `recording a trade preserves an already-seen reminder`() {
        val ledger = ReputationLedger()
        ledger.markAntiScamReminderSeen(ALICE, "alice")
        ledger.recordCompletedTrade(ALICE, "alice", NOW)

        assertTrue(
            ledger.hasSeenAntiScamReminder(ALICE),
            "the reminder flag must survive a later trade",
        )
    }

    @Test
    fun `leaderboard is ordered and excludes players with no trades`() {
        val ledger = ReputationLedger()
        repeat(3) { ledger.recordCompletedTrade(ALICE, "alice", NOW) }
        ledger.recordCompletedTrade(Fixtures.BOB, "bob", NOW)
        ledger.markAntiScamReminderSeen(Fixtures.CARLA, "carla")

        val leaders = ledger.leaderboard(limit = 10)
        assertEquals(listOf("alice", "bob"), leaders.map { it.playerName })
    }

    @Test
    fun `restore replaces the ledger`() {
        val ledger = ReputationLedger()
        ledger.recordCompletedTrade(ALICE, "alice", NOW)
        ledger.restore(listOf(ReputationRecord(Fixtures.BOB, "bob", completedTrades = 9)))

        assertEquals(0, ledger.completedTrades(ALICE))
        assertEquals(9, ledger.completedTrades(Fixtures.BOB))
    }
}

class PendingMatchTest {

    private val match = PendingMatch(
        id = "MMMMM",
        wantListingId = "AAAAA",
        haveListingId = "BBBBB",
        wantPlayerUuid = ALICE,
        havePlayerUuid = Fixtures.BOB,
        createdAt = NOW,
        expiresAt = NOW + ONE_HOUR,
    )

    @Test
    fun `participants are recognised and outsiders are not`() {
        assertTrue(match.involves(ALICE))
        assertTrue(match.involves(Fixtures.BOB))
        assertFalse(match.involves(Fixtures.CARLA))
    }

    @Test
    fun `counterpart resolution flips correctly`() {
        assertEquals(Fixtures.BOB, match.counterpartOf(ALICE))
        assertEquals(ALICE, match.counterpartOf(Fixtures.BOB))
        assertNull(match.counterpartOf(Fixtures.CARLA))
    }

    @Test
    fun `each participant maps to their own listing`() {
        assertEquals("AAAAA", match.listingIdFor(ALICE))
        assertEquals("BBBBB", match.listingIdFor(Fixtures.BOB))
        assertNull(match.listingIdFor(Fixtures.CARLA))
    }

    @Test
    fun `activity respects the confirmation window`() {
        assertTrue(match.isActiveAt(NOW))
        assertFalse(match.isActiveAt(NOW + ONE_HOUR))
    }
}
