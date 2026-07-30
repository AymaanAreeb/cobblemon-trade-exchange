/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.notify

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.tradeexchange.TradeExchange
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Fire-and-forget Discord webhook delivery.
 *
 * Design constraints, in priority order:
 *
 *  1. **Never block the server thread.** Callers only ever [enqueue]; a single
 *     daemon worker owns all network I/O. If the queue is full the message is
 *     dropped with a warning - a laggy Discord must not become a laggy server.
 *  2. **Best effort.** Transient failures (timeouts, 5xx, 429) are retried with
 *     backoff; a 4xx is treated as misconfiguration, logged once, and dropped,
 *     because retrying a bad URL forever just fills the log.
 *  3. **Serialised.** One worker means messages arrive in order and we never
 *     open a burst of sockets when several matches land at once.
 */
class DiscordWebhook(
    private val queueCapacity: Int = 64,
) : AutoCloseable {

    private data class Delivery(val url: String, val payload: String, val description: String)

    private val queue = ArrayBlockingQueue<Delivery>(queueCapacity)

    private val client: HttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()
    }

    @Volatile
    private var running = true

    private val worker = Thread({ drain() }, "trade-exchange-webhook").apply {
        isDaemon = true
        // Below normal priority: this is never more important than ticking.
        priority = Thread.NORM_PRIORITY - 1
        start()
    }

    /**
     * Queues a payload. Returns `false` if the message was dropped, which only
     * happens when the queue is saturated.
     */
    fun enqueue(url: String, payload: JsonObject, description: String): Boolean {
        if (!running) return false
        if (!isPlausibleWebhookUrl(url)) {
            TradeExchange.LOGGER.warn(
                "Refusing to send to a webhook URL that is not a Discord webhook. " +
                    "Set one with /tradeexchange config webhook <url>.",
            )
            return false
        }

        val accepted = queue.offer(Delivery(url, payload.toString(), description))
        if (!accepted) {
            TradeExchange.LOGGER.warn("Webhook queue is full; dropped notification: {}", description)
        }
        return accepted
    }

    private fun drain() {
        while (running) {
            val delivery = try {
                queue.poll(1, TimeUnit.SECONDS) ?: continue
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
            runCatching { deliver(delivery) }.onFailure {
                TradeExchange.LOGGER.warn("Webhook delivery for '{}' failed", delivery.description, it)
            }
        }
    }

    private fun deliver(delivery: Delivery) {
        var backoffMillis = INITIAL_BACKOFF_MILLIS

        for (attempt in 1..MAX_ATTEMPTS) {
            if (!running) return

            val request = HttpRequest.newBuilder(URI.create(delivery.url))
                .header("Content-Type", "application/json")
                .header("User-Agent", USER_AGENT)
                .timeout(Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.ofString(delivery.payload))
                .build()

            val outcome = runCatching {
                client.send(request, HttpResponse.BodyHandlers.ofString())
            }

            val response = outcome.getOrNull()
            if (response == null) {
                // Network-level failure: worth a retry.
                if (attempt == MAX_ATTEMPTS) {
                    TradeExchange.LOGGER.warn(
                        "Webhook '{}' gave up after {} attempts: {}",
                        delivery.description,
                        MAX_ATTEMPTS,
                        outcome.exceptionOrNull()?.message,
                    )
                    return
                }
                backoffMillis = sleepBackoff(backoffMillis, null)
                continue
            }

            val status = response.statusCode()
            when {
                status in 200..299 -> return

                status == 429 -> {
                    // Discord tells us how long to wait; prefer its number.
                    val retryAfter = response.headers().firstValue("Retry-After").orElse(null)
                    if (attempt == MAX_ATTEMPTS) {
                        TradeExchange.LOGGER.warn("Webhook '{}' rate limited; dropped", delivery.description)
                        return
                    }
                    backoffMillis = sleepBackoff(backoffMillis, retryAfter)
                }

                status >= 500 -> {
                    if (attempt == MAX_ATTEMPTS) {
                        TradeExchange.LOGGER.warn(
                            "Webhook '{}' failed with HTTP {} after {} attempts",
                            delivery.description,
                            status,
                            MAX_ATTEMPTS,
                        )
                        return
                    }
                    backoffMillis = sleepBackoff(backoffMillis, null)
                }

                else -> {
                    // 4xx: the URL or payload is wrong. Retrying will not help.
                    TradeExchange.LOGGER.warn(
                        "Webhook '{}' rejected with HTTP {}. Check the configured URL is still valid.",
                        delivery.description,
                        status,
                    )
                    return
                }
            }
        }
    }

    /** Sleeps, then returns the next (doubled, capped) backoff. */
    private fun sleepBackoff(currentMillis: Long, retryAfterHeader: String?): Long {
        val headerMillis = retryAfterHeader
            ?.toDoubleOrNull()
            ?.let { (it * 1000).toLong() }
            ?.coerceAtMost(MAX_BACKOFF_MILLIS)

        val waitMillis = headerMillis ?: currentMillis
        try {
            Thread.sleep(waitMillis)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return (currentMillis * 2).coerceAtMost(MAX_BACKOFF_MILLIS)
    }

    override fun close() {
        running = false
        worker.interrupt()
        // Best-effort: give an in-flight POST a moment, but never hold up shutdown.
        runCatching { worker.join(2_000) }
    }

    companion object {
        private const val MAX_ATTEMPTS = 3
        private const val INITIAL_BACKOFF_MILLIS = 1_000L
        private const val MAX_BACKOFF_MILLIS = 15_000L
        private const val USER_AGENT = "CobblemonTradeExchange (+https://modrinth.com)"

        /**
         * Guards against a mistyped or malicious URL.
         *
         * Requiring HTTPS on a Discord host keeps an admin from accidentally
         * pointing the mod at an internal service, and means the mod cannot be
         * repurposed as a general-purpose request forwarder from inside the
         * server's network.
         */
        fun isPlausibleWebhookUrl(url: String): Boolean {
            val uri = runCatching { URI.create(url.trim()) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            val host = uri.host?.lowercase() ?: return false
            return DISCORD_HOSTS.any { host == it || host.endsWith(".$it") }
        }

        private val DISCORD_HOSTS = listOf("discord.com", "discordapp.com")

        /**
         * Builds a Discord embed payload.
         *
         * `allowed_mentions` is always empty: player-controlled text ends up in
         * these messages, and nobody's Discord should be pingable by naming a
         * Pokemon `@everyone`.
         */
        fun embedPayload(
            title: String,
            description: String,
            colour: Int,
            fields: List<Pair<String, String>> = emptyList(),
        ): JsonObject = JsonObject().apply {
            add("allowed_mentions", JsonObject().apply { add("parse", JsonArray()) })
            add("embeds", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("title", title.take(256))
                    addProperty("description", description.take(4096))
                    addProperty("color", colour)
                    if (fields.isNotEmpty()) {
                        add("fields", JsonArray().apply {
                            fields.take(25).forEach { (name, value) ->
                                add(JsonObject().apply {
                                    addProperty("name", name.take(256))
                                    addProperty("value", value.take(1024))
                                    addProperty("inline", true)
                                })
                            }
                        })
                    }
                })
            })
        }

        const val COLOUR_NEW_LISTING: Int = 0x5865F2
        const val COLOUR_MATCH: Int = 0x57F287
    }
}
