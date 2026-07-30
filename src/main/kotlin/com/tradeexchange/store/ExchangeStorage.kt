/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.store

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.tradeexchange.TradeExchange
import com.tradeexchange.domain.ExchangeBook
import com.tradeexchange.domain.Listing
import com.tradeexchange.domain.ListingSide
import com.tradeexchange.domain.ListingStatus
import com.tradeexchange.domain.PendingMatch
import com.tradeexchange.domain.PokemonSnapshot
import com.tradeexchange.domain.ReputationLedger
import com.tradeexchange.domain.ReputationRecord
import com.tradeexchange.domain.StatId
import com.tradeexchange.domain.WantCriteria
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Flat-file persistence for the exchange book, stored per world save.
 *
 * Deliberately JSON on disk rather than SQLite: the audience is a single
 * Minecraft server whose book holds tens to low thousands of rows, the whole
 * data set is already held in memory, and a plain file drops a native JDBC
 * driver from the jar, keeps the save directory readable and hand-fixable by
 * server admins, and travels with a world backup automatically.
 *
 * Every record is read and written field by field with an explicit
 * [SCHEMA_VERSION]. Reflection-based serialization would silently break the
 * moment a field is renamed; this way a future format change is a visible,
 * deliberate migration.
 *
 * Rows that fail to parse are skipped with a warning rather than aborting the
 * load, so one bad listing cannot cost a server its whole trade book.
 */
class ExchangeStorage(private val directory: Path) {

    private val listingsFile: Path = directory.resolve("listings.json")
    private val reputationFile: Path = directory.resolve("reputation.json")

    // ------------------------------------------------------------------- load

    fun loadInto(book: ExchangeBook, ledger: ReputationLedger) {
        loadListings(book)
        loadReputation(ledger)
    }

    private fun loadListings(book: ExchangeBook) {
        val root = readJson(listingsFile) ?: return

        val listings = ArrayList<Listing>()
        root.getAsJsonArray("listings")?.forEach { element ->
            runCatching { readListing(element.asJsonObject) }
                .onSuccess { listings.add(it) }
                .onFailure { TradeExchange.LOGGER.warn("Skipping unreadable listing row", it) }
        }

        val matches = ArrayList<PendingMatch>()
        root.getAsJsonArray("pendingMatches")?.forEach { element ->
            runCatching { readMatch(element.asJsonObject) }
                .onSuccess { matches.add(it) }
                .onFailure { TradeExchange.LOGGER.warn("Skipping unreadable pending match row", it) }
        }

        // Only keep matches whose listings both survived the load.
        val listingIds = listings.mapTo(HashSet()) { it.id }
        val usableMatches = matches.filter {
            it.wantListingId in listingIds && it.haveListingId in listingIds
        }

        book.restore(listings, usableMatches)
        TradeExchange.LOGGER.info(
            "Loaded {} listings and {} pending matches from {}",
            listings.size,
            usableMatches.size,
            listingsFile.fileName,
        )
    }

    private fun loadReputation(ledger: ReputationLedger) {
        val root = readJson(reputationFile) ?: return

        val records = ArrayList<ReputationRecord>()
        root.getAsJsonArray("players")?.forEach { element ->
            runCatching { readReputation(element.asJsonObject) }
                .onSuccess { records.add(it) }
                .onFailure { TradeExchange.LOGGER.warn("Skipping unreadable reputation row", it) }
        }
        ledger.restore(records)
        TradeExchange.LOGGER.info("Loaded reputation for {} players", records.size)
    }

    private fun readJson(path: Path): JsonObject? {
        if (!Files.exists(path)) return null
        return runCatching {
            Files.newBufferedReader(path).use { JsonParser.parseReader(it).asJsonObject }
        }.getOrElse { error ->
            // Keep the unreadable file so an admin can inspect it, and carry on
            // with an empty book rather than refusing to start.
            val backup = path.resolveSibling("${path.fileName}.corrupt")
            runCatching { Files.move(path, backup, StandardCopyOption.REPLACE_EXISTING) }
            TradeExchange.LOGGER.error(
                "Could not parse {}; it has been moved aside to {} and an empty book will be used.",
                path.fileName,
                backup.fileName,
                error,
            )
            null
        }
    }

    // ------------------------------------------------------------------- save

    fun saveListings(book: ExchangeBook) {
        val root = JsonObject().apply {
            addProperty("schemaVersion", SCHEMA_VERSION)
            addProperty("savedAt", System.currentTimeMillis())
            add("listings", JsonArray().apply { book.allListings().forEach { add(writeListing(it)) } })
            add("pendingMatches", JsonArray().apply { book.allMatches().forEach { add(writeMatch(it)) } })
        }
        writeJson(listingsFile, root)
    }

    fun saveReputation(ledger: ReputationLedger) {
        val root = JsonObject().apply {
            addProperty("schemaVersion", SCHEMA_VERSION)
            addProperty("savedAt", System.currentTimeMillis())
            add("players", JsonArray().apply { ledger.all().forEach { add(writeReputation(it)) } })
        }
        writeJson(reputationFile, root)
    }

    private fun writeJson(path: Path, root: JsonObject) {
        runCatching {
            Files.createDirectories(directory)
            val temporary = path.resolveSibling("${path.fileName}.tmp")
            Files.newBufferedWriter(temporary).use { GSON.toJson(root, it) }
            // ATOMIC_MOVE where the filesystem supports it, so a crash mid-save
            // can never leave a half-written trade book in the world folder.
            runCatching {
                Files.move(
                    temporary,
                    path,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }.recoverCatching {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
            }.getOrThrow()
        }.onFailure {
            TradeExchange.LOGGER.error("Failed to save {}", path.fileName, it)
        }
    }

    // -------------------------------------------------------- record encoding

    private fun writeListing(listing: Listing): JsonObject = JsonObject().apply {
        addProperty("id", listing.id)
        addProperty("playerUuid", listing.playerUuid)
        addProperty("playerName", listing.playerName)
        addProperty("side", listing.side.name)
        addProperty("createdAt", listing.createdAt)
        addProperty("expiresAt", listing.expiresAt)
        addProperty("status", listing.status.name)
        listing.storageReference?.let { addProperty("storageReference", it) }
        listing.seekingKey?.let { addProperty("seekingKey", it) }
        listing.seekingName?.let { addProperty("seekingName", it) }

        listing.criteria?.let { criteria ->
            add("criteria", JsonObject().apply {
                addProperty("speciesKey", criteria.speciesKey)
                addProperty("speciesName", criteria.speciesName)
                criteria.requireShiny?.let { addProperty("requireShiny", it) }
                criteria.minIvs?.let { addProperty("minIvs", it) }
                criteria.natureKey?.let { addProperty("natureKey", it) }
                criteria.natureName?.let { addProperty("natureName", it) }
                criteria.offeringKey?.let { addProperty("offeringKey", it) }
                criteria.offeringName?.let { addProperty("offeringName", it) }
            })
        }

        listing.offered?.let { offered ->
            add("offered", JsonObject().apply {
                addProperty("pokemonUuid", offered.pokemonUuid)
                addProperty("speciesKey", offered.speciesKey)
                addProperty("speciesName", offered.speciesName)
                addProperty("shiny", offered.shiny)
                offered.natureKey?.let { addProperty("natureKey", it) }
                offered.natureName?.let { addProperty("natureName", it) }
                addProperty("level", offered.level)
                offered.nickname?.let { addProperty("nickname", it) }
                offered.gender?.let { addProperty("gender", it) }
                add("ivs", JsonObject().apply {
                    StatId.entries.forEach { stat -> addProperty(stat.name, offered.iv(stat)) }
                })
            })
        }
    }

    private fun readListing(json: JsonObject): Listing {
        val side = ListingSide.valueOf(json.get("side").asString)

        val criteria = json.getAsJsonObject("criteria")?.let { node ->
            WantCriteria(
                speciesKey = node.get("speciesKey").asString,
                speciesName = node.get("speciesName")?.asString ?: node.get("speciesKey").asString,
                requireShiny = node.get("requireShiny")?.asBoolean,
                minIvs = node.get("minIvs")?.asInt,
                natureKey = node.get("natureKey")?.asString,
                natureName = node.get("natureName")?.asString,
                offeringKey = node.get("offeringKey")?.asString,
                offeringName = node.get("offeringName")?.asString,
            )
        }

        val offered = json.getAsJsonObject("offered")?.let { node ->
            val ivsNode = node.getAsJsonObject("ivs")
            val ivs = StatId.entries.associateWith { stat ->
                runCatching { ivsNode?.get(stat.name)?.asInt ?: 0 }.getOrDefault(0)
            }
            PokemonSnapshot(
                pokemonUuid = node.get("pokemonUuid").asString,
                speciesKey = node.get("speciesKey").asString,
                speciesName = node.get("speciesName")?.asString ?: node.get("speciesKey").asString,
                shiny = node.get("shiny")?.asBoolean ?: false,
                natureKey = node.get("natureKey")?.asString,
                natureName = node.get("natureName")?.asString,
                ivs = ivs,
                level = node.get("level")?.asInt ?: 1,
                nickname = node.get("nickname")?.asString,
                gender = node.get("gender")?.asString,
            )
        }

        return Listing(
            id = json.get("id").asString,
            playerUuid = json.get("playerUuid").asString,
            playerName = json.get("playerName")?.asString ?: "?",
            side = side,
            createdAt = json.get("createdAt").asLong,
            expiresAt = json.get("expiresAt").asLong,
            status = runCatching { ListingStatus.valueOf(json.get("status").asString) }
                .getOrDefault(ListingStatus.ACTIVE),
            criteria = criteria,
            offered = offered,
            storageReference = json.get("storageReference")?.asString,
            seekingKey = json.get("seekingKey")?.asString,
            seekingName = json.get("seekingName")?.asString,
        )
    }

    private fun writeMatch(match: PendingMatch): JsonObject = JsonObject().apply {
        addProperty("id", match.id)
        addProperty("wantListingId", match.wantListingId)
        addProperty("haveListingId", match.haveListingId)
        addProperty("wantPlayerUuid", match.wantPlayerUuid)
        addProperty("havePlayerUuid", match.havePlayerUuid)
        addProperty("createdAt", match.createdAt)
        addProperty("expiresAt", match.expiresAt)
        addProperty("score", match.score)
    }

    private fun readMatch(json: JsonObject): PendingMatch = PendingMatch(
        id = json.get("id").asString,
        wantListingId = json.get("wantListingId").asString,
        haveListingId = json.get("haveListingId").asString,
        wantPlayerUuid = json.get("wantPlayerUuid").asString,
        havePlayerUuid = json.get("havePlayerUuid").asString,
        createdAt = json.get("createdAt").asLong,
        expiresAt = json.get("expiresAt").asLong,
        score = json.get("score")?.asInt ?: 0,
    )

    private fun writeReputation(record: ReputationRecord): JsonObject = JsonObject().apply {
        addProperty("playerUuid", record.playerUuid)
        addProperty("playerName", record.playerName)
        addProperty("completedTrades", record.completedTrades)
        record.lastTradeAt?.let { addProperty("lastTradeAt", it) }
        addProperty("antiScamReminderSeen", record.antiScamReminderSeen)
    }

    private fun readReputation(json: JsonObject): ReputationRecord = ReputationRecord(
        playerUuid = json.get("playerUuid").asString,
        playerName = json.get("playerName")?.asString ?: "?",
        completedTrades = json.get("completedTrades")?.asInt ?: 0,
        lastTradeAt = json.get("lastTradeAt")?.asLong,
        antiScamReminderSeen = json.get("antiScamReminderSeen")?.asBoolean ?: false,
    )

    companion object {
        const val SCHEMA_VERSION: Int = 1
        private val GSON = GsonBuilder().setPrettyPrinting().create()
    }
}
