/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.config

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.tradeexchange.TradeExchange
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Server-wide settings, stored as JSON in the instance's `config/` directory.
 *
 * Read and written by hand rather than by reflection: every field is clamped to
 * a sane range on load, unknown keys are ignored, and missing keys fall back to
 * the default. That means a hand-edited or older config file degrades gracefully
 * instead of throwing during server start.
 */
data class TradeExchangeConfig(
    /** How long a listing stays on the book before expiring. */
    val listingExpiryHours: Int = 48,
    /** Ceiling on simultaneous open listings per player, to stop book spam. */
    val maxActiveListingsPerPlayer: Int = 10,
    /** How long a surfaced match stays confirmable. */
    val matchConfirmTimeoutMinutes: Int = 10,
    /** Expiry handed to Cobblemon's own trade request when a match is confirmed. */
    val nativeTradeRequestExpirySeconds: Int = 60,
    /** How long closed listings are kept before being pruned from disk. */
    val closedListingRetentionHours: Int = 72,
    /** Show an on-screen title in addition to the chat message when a match lands. */
    val showTitleOnMatch: Boolean = true,
    /** Append the one-time anti-scam notice to a player's first match. */
    val antiScamReminder: Boolean = true,
    /** Allow listing Pokemon that are in the PC rather than the party. */
    val allowPcListings: Boolean = true,
    /** Discord webhook URL, or blank to disable outgoing webhooks entirely. */
    val discordWebhookUrl: String = "",
    val webhookOnNewListing: Boolean = true,
    val webhookOnMatch: Boolean = true,
) {
    val listingExpiryMillis: Long
        get() = listingExpiryHours * 3_600_000L

    val matchConfirmTimeoutMillis: Long
        get() = matchConfirmTimeoutMinutes * 60_000L

    val closedListingRetentionMillis: Long
        get() = closedListingRetentionHours * 3_600_000L

    val webhookEnabled: Boolean
        get() = discordWebhookUrl.isNotBlank()

    /** Clamps every field into a range the rest of the mod can rely on. */
    fun sanitized(): TradeExchangeConfig = copy(
        listingExpiryHours = listingExpiryHours.coerceIn(1, 24 * 30),
        maxActiveListingsPerPlayer = maxActiveListingsPerPlayer.coerceIn(1, 200),
        matchConfirmTimeoutMinutes = matchConfirmTimeoutMinutes.coerceIn(1, 24 * 60),
        nativeTradeRequestExpirySeconds = nativeTradeRequestExpirySeconds.coerceIn(10, 600),
        closedListingRetentionHours = closedListingRetentionHours.coerceIn(1, 24 * 90),
        discordWebhookUrl = discordWebhookUrl.trim(),
    )

    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("listingExpiryHours", listingExpiryHours)
        addProperty("maxActiveListingsPerPlayer", maxActiveListingsPerPlayer)
        addProperty("matchConfirmTimeoutMinutes", matchConfirmTimeoutMinutes)
        addProperty("nativeTradeRequestExpirySeconds", nativeTradeRequestExpirySeconds)
        addProperty("closedListingRetentionHours", closedListingRetentionHours)
        addProperty("showTitleOnMatch", showTitleOnMatch)
        addProperty("antiScamReminder", antiScamReminder)
        addProperty("allowPcListings", allowPcListings)
        addProperty("discordWebhookUrl", discordWebhookUrl)
        addProperty("webhookOnNewListing", webhookOnNewListing)
        addProperty("webhookOnMatch", webhookOnMatch)
    }

    companion object {
        private val GSON = GsonBuilder().setPrettyPrinting().create()

        fun fromJson(json: JsonObject): TradeExchangeConfig {
            val defaults = TradeExchangeConfig()

            fun int(key: String, fallback: Int): Int =
                runCatching { json.get(key)?.asInt ?: fallback }.getOrDefault(fallback)

            fun bool(key: String, fallback: Boolean): Boolean =
                runCatching { json.get(key)?.asBoolean ?: fallback }.getOrDefault(fallback)

            fun str(key: String, fallback: String): String =
                runCatching { json.get(key)?.asString ?: fallback }.getOrDefault(fallback)

            return TradeExchangeConfig(
                listingExpiryHours = int("listingExpiryHours", defaults.listingExpiryHours),
                maxActiveListingsPerPlayer = int("maxActiveListingsPerPlayer", defaults.maxActiveListingsPerPlayer),
                matchConfirmTimeoutMinutes = int("matchConfirmTimeoutMinutes", defaults.matchConfirmTimeoutMinutes),
                nativeTradeRequestExpirySeconds = int(
                    "nativeTradeRequestExpirySeconds",
                    defaults.nativeTradeRequestExpirySeconds,
                ),
                closedListingRetentionHours = int("closedListingRetentionHours", defaults.closedListingRetentionHours),
                showTitleOnMatch = bool("showTitleOnMatch", defaults.showTitleOnMatch),
                antiScamReminder = bool("antiScamReminder", defaults.antiScamReminder),
                allowPcListings = bool("allowPcListings", defaults.allowPcListings),
                discordWebhookUrl = str("discordWebhookUrl", defaults.discordWebhookUrl),
                webhookOnNewListing = bool("webhookOnNewListing", defaults.webhookOnNewListing),
                webhookOnMatch = bool("webhookOnMatch", defaults.webhookOnMatch),
            ).sanitized()
        }

        /**
         * Loads the config, writing a default file if none exists. A corrupt
         * file is reported and replaced in memory by defaults rather than
         * preventing the server from starting - a broken trade config should
         * never be the reason a server will not boot.
         */
        fun load(path: Path): TradeExchangeConfig {
            if (!Files.exists(path)) {
                val defaults = TradeExchangeConfig()
                runCatching { save(path, defaults) }.onFailure {
                    TradeExchange.LOGGER.warn("Could not write default config to {}", path, it)
                }
                return defaults
            }

            return runCatching {
                Files.newBufferedReader(path).use { reader ->
                    fromJson(JsonParser.parseReader(reader).asJsonObject)
                }
            }.getOrElse { error ->
                TradeExchange.LOGGER.error(
                    "Config at {} could not be read; falling back to defaults. Fix or delete the file.",
                    path,
                    error,
                )
                TradeExchangeConfig()
            }
        }

        fun save(path: Path, config: TradeExchangeConfig) {
            path.parent?.let { Files.createDirectories(it) }
            // Write beside the target and move into place, so an interrupted
            // save cannot leave a truncated config behind.
            val temporary = path.resolveSibling("${path.fileName}.tmp")
            Files.newBufferedWriter(temporary).use { writer ->
                GSON.toJson(config.toJson(), writer)
            }
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
