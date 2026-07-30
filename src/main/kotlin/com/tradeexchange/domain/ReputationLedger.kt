/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.domain

/**
 * Per-player trade history.
 *
 * This is a *count*, not a rating. There is no way for one player to lower
 * another's number, which is deliberate: a score that can be pushed down
 * becomes a harassment tool, and a score that can be pushed up by self-dealing
 * is worthless. A plain "completed trades" counter, incremented only when
 * Cobblemon itself reports a finished trade, is honest about what it measures.
 *
 * [antiScamReminderSeen] backs the one-time safety notice, so veterans are not
 * lectured on every match.
 */
data class ReputationRecord(
    val playerUuid: String,
    val playerName: String,
    val completedTrades: Int = 0,
    val lastTradeAt: Long? = null,
    val antiScamReminderSeen: Boolean = false,
)

class ReputationLedger {
    private val records = LinkedHashMap<String, ReputationRecord>()

    var revision: Long = 0L
        private set

    fun restore(loaded: Collection<ReputationRecord>) {
        records.clear()
        loaded.forEach { records[it.playerUuid] = it }
        revision++
    }

    fun record(playerUuid: String): ReputationRecord? = records[playerUuid]

    fun completedTrades(playerUuid: String): Int = records[playerUuid]?.completedTrades ?: 0

    fun all(): List<ReputationRecord> = records.values.toList()

    /** Increments a player's completed-trade count, creating the record if needed. */
    fun recordCompletedTrade(playerUuid: String, playerName: String, at: Long): ReputationRecord {
        val existing = records[playerUuid]
        val updated = existing?.copy(
            playerName = playerName,
            completedTrades = existing.completedTrades + 1,
            lastTradeAt = at,
        ) ?: ReputationRecord(
            playerUuid = playerUuid,
            playerName = playerName,
            completedTrades = 1,
            lastTradeAt = at,
        )
        records[playerUuid] = updated
        revision++
        return updated
    }

    fun hasSeenAntiScamReminder(playerUuid: String): Boolean =
        records[playerUuid]?.antiScamReminderSeen == true

    /**
     * Marks the safety notice as shown. Returns `true` if this call is what
     * flipped it, so the caller can decide whether to append the notice.
     */
    fun markAntiScamReminderSeen(playerUuid: String, playerName: String): Boolean {
        val existing = records[playerUuid]
        if (existing?.antiScamReminderSeen == true) return false

        records[playerUuid] = existing?.copy(playerName = playerName, antiScamReminderSeen = true)
            ?: ReputationRecord(
                playerUuid = playerUuid,
                playerName = playerName,
                antiScamReminderSeen = true,
            )
        revision++
        return true
    }

    /** Top traders, for `/tradeexchange admin report`. */
    fun leaderboard(limit: Int): List<ReputationRecord> =
        records.values
            .filter { it.completedTrades > 0 }
            .sortedWith(compareByDescending<ReputationRecord> { it.completedTrades }.thenBy { it.playerName })
            .take(limit)
}
