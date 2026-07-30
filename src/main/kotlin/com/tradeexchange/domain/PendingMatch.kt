/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.domain

/**
 * A surfaced match awaiting a human decision.
 *
 * Nothing about a pending match moves a Pokemon. It exists so that the
 * clickable "confirm" in chat has a short, unguessable handle to refer to, and
 * so the ownership re-check at confirmation time knows which two listings to
 * re-validate. The actual exchange only ever happens inside Cobblemon's own
 * trade GUI.
 */
data class PendingMatch(
    val id: String,
    val wantListingId: String,
    val haveListingId: String,
    val wantPlayerUuid: String,
    val havePlayerUuid: String,
    val createdAt: Long,
    val expiresAt: Long,
    /** Score at the time of surfacing, kept for the admin report. */
    val score: Int = 0,
) {
    fun isActiveAt(now: Long): Boolean = now < expiresAt

    fun involves(playerUuid: String): Boolean =
        playerUuid == wantPlayerUuid || playerUuid == havePlayerUuid

    /** The other party's UUID, or `null` if [playerUuid] is not part of this match. */
    fun counterpartOf(playerUuid: String): String? = when (playerUuid) {
        wantPlayerUuid -> havePlayerUuid
        havePlayerUuid -> wantPlayerUuid
        else -> null
    }

    /** The listing belonging to [playerUuid], or `null` if not a participant. */
    fun listingIdFor(playerUuid: String): String? = when (playerUuid) {
        wantPlayerUuid -> wantListingId
        havePlayerUuid -> haveListingId
        else -> null
    }
}
