/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.domain

/**
 * In-memory store of every listing and pending match on this server.
 *
 * Threading: this class is **not** synchronized. Every caller runs on the
 * server thread (command execution, tick-driven expiry, and Cobblemon's trade
 * event, which is posted on the server thread). Persistence snapshots are taken
 * on the server thread too and only the resulting immutable list is handed to
 * the I/O thread. Keeping the book single-threaded is what lets it stay a plain
 * pure-Kotlin object with no locking.
 *
 * Insertion order is preserved so that "oldest first" tie-breaks and the admin
 * report are stable.
 */
class ExchangeBook(
    private val ids: ShortIdGenerator = ShortIdGenerator(),
) {
    private val listings = LinkedHashMap<String, Listing>()
    private val pendingMatches = LinkedHashMap<String, PendingMatch>()

    /** Bumped on every mutation so the persistence layer can skip clean saves. */
    var revision: Long = 0L
        private set

    // ---------------------------------------------------------------- listings

    fun newListingId(): String = ids.generate { listings.containsKey(it) }

    fun newMatchId(): String = ids.generate { pendingMatches.containsKey(it) }

    fun put(listing: Listing) {
        listings[listing.id] = listing
        revision++
    }

    /** Bulk load used when restoring from disk; does not generate ids. */
    fun restore(loadedListings: Collection<Listing>, loadedMatches: Collection<PendingMatch>) {
        listings.clear()
        pendingMatches.clear()
        loadedListings.forEach { listings[it.id] = it }
        loadedMatches.forEach { pendingMatches[it.id] = it }
        revision++
    }

    fun listing(id: String): Listing? = listings[ShortIdGenerator.normalize(id)]

    fun allListings(): List<Listing> = listings.values.toList()

    fun activeListings(now: Long): List<Listing> = listings.values.filter { it.isActiveAt(now) }

    fun activeListings(side: ListingSide, now: Long): List<Listing> =
        listings.values.filter { it.side == side && it.isActiveAt(now) }

    fun listingsOf(playerUuid: String, activeOnly: Boolean, now: Long): List<Listing> =
        listings.values.filter {
            it.playerUuid == playerUuid && (!activeOnly || it.isActiveAt(now))
        }

    fun activeCountFor(playerUuid: String, now: Long): Int =
        listings.values.count { it.playerUuid == playerUuid && it.isActiveAt(now) }

    /**
     * Active HAVE listings that point at [pokemonUuid]. Used to invalidate
     * listings when a Pokemon is traded away or fails re-validation.
     */
    fun activeListingsForPokemon(pokemonUuid: String, now: Long): List<Listing> =
        listings.values.filter {
            it.isActiveAt(now) && it.offered?.pokemonUuid == pokemonUuid
        }

    /**
     * Moves a listing to a terminal status. Returns the updated listing, or
     * `null` if the id is unknown or the listing was already closed.
     */
    fun close(id: String, status: ListingStatus): Listing? {
        val normalizedId = ShortIdGenerator.normalize(id)
        val existing = listings[normalizedId] ?: return null
        if (!existing.status.isOpen) return null

        val updated = existing.withStatus(status)
        listings[normalizedId] = updated
        // Any pending match built on this listing is now meaningless.
        dropMatchesReferencing(normalizedId)
        revision++
        return updated
    }

    /**
     * Marks every open listing whose window has elapsed as [ListingStatus.EXPIRED]
     * and returns them, so callers can notify the owners exactly once.
     */
    fun expireDueListings(now: Long): List<Listing> {
        val due = listings.values.filter { it.isExpiredAt(now) }
        if (due.isEmpty()) return emptyList()

        val expired = ArrayList<Listing>(due.size)
        for (listing in due) {
            val updated = listing.withStatus(ListingStatus.EXPIRED)
            listings[listing.id] = updated
            dropMatchesReferencing(listing.id)
            expired.add(updated)
        }
        revision++
        return expired
    }

    /**
     * Drops listings that reached a terminal status long enough ago that nobody
     * needs to see them again. Keeps the on-disk file from growing without
     * bound on a long-lived server.
     */
    fun pruneClosedListings(now: Long, retainMillis: Long): Int {
        val removable = listings.values.filter {
            !it.status.isOpen && now - it.expiresAt > retainMillis
        }
        removable.forEach { listings.remove(it.id) }
        if (removable.isNotEmpty()) revision++
        return removable.size
    }

    // --------------------------------------------------------- pending matches

    fun put(match: PendingMatch) {
        pendingMatches[match.id] = match
        revision++
    }

    fun match(id: String): PendingMatch? = pendingMatches[ShortIdGenerator.normalize(id)]

    fun allMatches(): List<PendingMatch> = pendingMatches.values.toList()

    fun activeMatches(now: Long): List<PendingMatch> = pendingMatches.values.filter { it.isActiveAt(now) }

    fun activeMatchesFor(playerUuid: String, now: Long): List<PendingMatch> =
        pendingMatches.values.filter { it.isActiveAt(now) && it.involves(playerUuid) }

    /**
     * True if these two listings already have a live pending match, so a player
     * editing an unrelated listing does not get pinged about the same pair twice.
     */
    fun hasActiveMatchFor(wantListingId: String, haveListingId: String, now: Long): Boolean =
        pendingMatches.values.any {
            it.isActiveAt(now) && it.wantListingId == wantListingId && it.haveListingId == haveListingId
        }

    fun removeMatch(id: String): PendingMatch? {
        val removed = pendingMatches.remove(ShortIdGenerator.normalize(id))
        if (removed != null) revision++
        return removed
    }

    /** Removes and returns pending matches whose confirmation window has closed. */
    fun expireDueMatches(now: Long): List<PendingMatch> {
        val due = pendingMatches.values.filter { !it.isActiveAt(now) }
        if (due.isEmpty()) return emptyList()
        due.forEach { pendingMatches.remove(it.id) }
        revision++
        return due
    }

    private fun dropMatchesReferencing(listingId: String) {
        val affected = pendingMatches.values.filter {
            it.wantListingId == listingId || it.haveListingId == listingId
        }
        affected.forEach { pendingMatches.remove(it.id) }
    }

    // ------------------------------------------------------------------ summary

    /** Counts for `/tradeexchange admin report`. */
    fun summary(now: Long): BookSummary = BookSummary(
        activeWants = activeListings(ListingSide.WANT, now).size,
        activeHaves = activeListings(ListingSide.HAVE, now).size,
        pendingMatches = activeMatches(now).size,
        closedListings = listings.values.count { !it.status.isOpen },
        totalTracked = listings.size,
    )
}

data class BookSummary(
    val activeWants: Int,
    val activeHaves: Int,
    val pendingMatches: Int,
    val closedListings: Int,
    val totalTracked: Int,
)
