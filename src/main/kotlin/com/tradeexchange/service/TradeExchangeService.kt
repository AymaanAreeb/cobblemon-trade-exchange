/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.service

import com.cobblemon.mod.common.api.events.pokemon.TradeEvent
import com.cobblemon.mod.common.trade.TradeManager
import com.tradeexchange.TradeExchange
import com.tradeexchange.config.TradeExchangeConfig
import com.tradeexchange.domain.ExchangeBook
import com.tradeexchange.domain.Listing
import com.tradeexchange.domain.ListingSide
import com.tradeexchange.domain.ListingStatus
import com.tradeexchange.domain.MatchCandidate
import com.tradeexchange.domain.MatchEngine
import com.tradeexchange.domain.PendingMatch
import com.tradeexchange.domain.ReputationLedger
import com.tradeexchange.domain.ShortIdGenerator
import com.tradeexchange.domain.WantCriteria
import com.tradeexchange.integration.LocateFailure
import com.tradeexchange.integration.LocateResult
import com.tradeexchange.integration.PokemonLocation
import com.tradeexchange.integration.PokemonLocator
import com.tradeexchange.integration.toSnapshot
import com.tradeexchange.notify.DiscordWebhook
import com.tradeexchange.notify.Notifier
import com.tradeexchange.store.ExchangeStorage
import com.tradeexchange.ui.Texts
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import java.nio.file.Path
import java.util.UUID

/**
 * The orchestrator: owns the book, decides when a match exists, and drives every
 * player-facing consequence.
 *
 * One instance exists per running server, created on server start and discarded
 * on stop. All public methods run on the server thread.
 *
 * The single most important rule in this class is that **it never moves a
 * Pokemon**. Confirming a match only asks Cobblemon to open its own trade
 * screen for the two players; the exchange itself is entirely Cobblemon's, which
 * means both players always see what is actually on the table before it happens.
 */
class TradeExchangeService(
    private val server: MinecraftServer,
    private val configPath: Path,
    private val storage: ExchangeStorage,
    private val webhook: DiscordWebhook,
    initialConfig: TradeExchangeConfig,
) {
    var config: TradeExchangeConfig = initialConfig
        private set

    val book = ExchangeBook()
    val ledger = ReputationLedger()

    private var lastSavedBookRevision = -1L
    private var lastSavedLedgerRevision = -1L
    private var ticksSinceMaintenance = 0

    // ------------------------------------------------------------- lifecycle

    fun load() {
        storage.loadInto(book, ledger)
        lastSavedBookRevision = book.revision
        lastSavedLedgerRevision = ledger.revision
    }

    /** Called every server tick; does real work only occasionally. */
    fun tick() {
        ticksSinceMaintenance++
        if (ticksSinceMaintenance < MAINTENANCE_INTERVAL_TICKS) return
        ticksSinceMaintenance = 0

        val now = now()
        expireListings(now)
        expireMatches(now)
        book.pruneClosedListings(now, config.closedListingRetentionMillis)
        save(force = false)
    }

    /** Persists only when something actually changed. */
    fun save(force: Boolean) {
        if (force || book.revision != lastSavedBookRevision) {
            storage.saveListings(book)
            lastSavedBookRevision = book.revision
        }
        if (force || ledger.revision != lastSavedLedgerRevision) {
            storage.saveReputation(ledger)
            lastSavedLedgerRevision = ledger.revision
        }
    }

    fun shutdown() {
        save(force = true)
    }

    /** Nudges a returning player about anything waiting for them. */
    fun onPlayerJoin(player: ServerPlayer) {
        val now = now()
        val uuid = player.stringUUID
        val matches = book.activeMatchesFor(uuid, now)
        if (matches.isEmpty()) return

        Notifier.chat(
            player,
            Texts.info(
                Component.literal("You have ")
                    .append(Component.literal("${matches.size}").withStyle(ChatFormatting.AQUA))
                    .append(
                        Component.literal(
                            if (matches.size == 1) " trade match waiting. " else " trade matches waiting. ",
                        ),
                    )
                    .append(
                        Texts.button(
                            label = "view",
                            command = "/poketrade",
                            hover = "Show your pending trade matches",
                            colour = ChatFormatting.AQUA,
                        ),
                    ),
            ),
        )
    }

    // ------------------------------------------------------------- listings

    /** Creates a WANT listing and immediately looks for a counterpart. */
    fun createWant(player: ServerPlayer, criteria: WantCriteria): Int {
        if (!withinListingBudget(player)) return 0

        val now = now()
        val listing = Listing(
            id = book.newListingId(),
            playerUuid = player.stringUUID,
            playerName = player.gameProfile.name,
            side = ListingSide.WANT,
            createdAt = now,
            expiresAt = now + config.listingExpiryMillis,
            criteria = criteria,
        )
        book.put(listing)

        Notifier.chat(
            player,
            Texts.info(
                Component.empty()
                    .append(Component.literal("Listed want "))
                    .append(Texts.listingId(listing.id))
                    .append(Component.literal(": "))
                    .append(Texts.describeWant(criteria))
                    .append(
                        Texts.muted(
                            " - expires in ${Texts.formatDuration(config.listingExpiryMillis)}.",
                        ),
                    ),
            ),
        )

        announceNewListing(listing)
        surfaceMatchesFor(listing, now)
        save(force = false)
        return 1
    }

    /**
     * Creates a HAVE listing from a Pokemon the player demonstrably owns.
     *
     * [location] has already passed [PokemonLocator]'s ownership and tradeability
     * checks, so this method is only responsible for the bookkeeping.
     */
    fun createHave(
        player: ServerPlayer,
        location: PokemonLocation,
        seekingKey: String?,
        seekingName: String?,
    ): Int {
        if (!withinListingBudget(player)) return 0

        val snapshot = location.pokemon.toSnapshot()
        val now = now()

        // One Pokemon, one open listing - otherwise the same Pokemon could be
        // promised to several people at once, which is exactly the confusion
        // this addon exists to remove.
        val existing = book.activeListingsForPokemon(snapshot.pokemonUuid, now)
        if (existing.isNotEmpty()) {
            Notifier.chat(
                player,
                Texts.failure(
                    "That Pokemon is already listed as #${existing.first().id}. " +
                        "Cancel that listing first if you want to change its terms.",
                ),
            )
            return 0
        }

        val listing = Listing(
            id = book.newListingId(),
            playerUuid = player.stringUUID,
            playerName = player.gameProfile.name,
            side = ListingSide.HAVE,
            createdAt = now,
            expiresAt = now + config.listingExpiryMillis,
            offered = snapshot,
            storageReference = location.reference,
            seekingKey = seekingKey,
            seekingName = seekingName,
        )
        book.put(listing)

        val message = Component.empty()
            .append(Component.literal("Listed "))
            .append(Texts.listingId(listing.id))
            .append(Component.literal(": "))
            .append(Texts.describeHave(snapshot))
        seekingName?.let { message.append(Texts.muted(" looking for $it")) }
        message.append(Texts.muted(" from your ${location.description}."))
        Notifier.chat(player, Texts.info(message))

        if (!location.inParty) {
            Notifier.chat(
                player,
                Texts.info(
                    Component.literal(
                        "Heads up: Cobblemon's trade screen only exchanges Pokemon from your party, " +
                            "so move this one into your party before you confirm a match.",
                    ).withStyle(ChatFormatting.YELLOW),
                ),
            )
        }

        announceNewListing(listing)
        surfaceMatchesFor(listing, now)
        save(force = false)
        return 1
    }

    private fun withinListingBudget(player: ServerPlayer): Boolean {
        val active = book.activeCountFor(player.stringUUID, now())
        if (active < config.maxActiveListingsPerPlayer) return true

        Notifier.chat(
            player,
            Texts.failure(
                "You already have $active active listings " +
                    "(the limit is ${config.maxActiveListingsPerPlayer}). " +
                    "Cancel one with /pokewant cancel <id>.",
            ),
        )
        return false
    }

    /** `/pokewant list` - a player's own open listings and pending matches. */
    fun showListings(player: ServerPlayer): Int {
        val now = now()
        val listings = book.listingsOf(player.stringUUID, activeOnly = true, now = now)
            .sortedBy { it.createdAt }

        if (listings.isEmpty()) {
            Notifier.chat(
                player,
                Texts.info("You have no active listings. Try /pokewant <species> or /pokehave <slot>."),
            )
            return 0
        }

        Notifier.chat(
            player,
            Texts.info("Your active listings (${listings.size}/${config.maxActiveListingsPerPlayer}):"),
        )
        listings.forEach { Notifier.chat(player, Texts.listingRow(it, now)) }

        val matches = book.activeMatchesFor(player.stringUUID, now)
        if (matches.isNotEmpty()) {
            Notifier.chat(
                player,
                Texts.info(
                    Component.literal("You have ${matches.size} pending match(es). ")
                        .append(
                            Texts.button(
                                label = "view",
                                command = "/poketrade",
                                hover = "Show pending matches",
                                colour = ChatFormatting.AQUA,
                            ),
                        ),
                ),
            )
        }
        return listings.size
    }

    /** `/poketrade` - pending matches with their confirm buttons. */
    fun showPendingMatches(player: ServerPlayer): Int {
        val now = now()
        val matches = book.activeMatchesFor(player.stringUUID, now)
        if (matches.isEmpty()) {
            Notifier.chat(player, Texts.info("You have no pending trade matches."))
            return 0
        }

        Notifier.chat(player, Texts.info("Pending trade matches:"))
        for (match in matches) {
            val want = book.listing(match.wantListingId) ?: continue
            val have = book.listing(match.haveListingId) ?: continue
            val viewerIsWanter = match.wantPlayerUuid == player.stringUUID
            val counterparty = if (viewerIsWanter) have.playerName else want.playerName

            val row = Component.empty()
                .append(Texts.listingId(match.id))
                .append(Texts.muted(" with "))
                .append(Component.literal(counterparty).withStyle(ChatFormatting.AQUA))
                .append(
                    Texts.reputationBadge(
                        ledger.completedTrades(
                            if (viewerIsWanter) match.havePlayerUuid else match.wantPlayerUuid,
                        ),
                    ),
                )
                .append(Component.literal(" - "))
                .append(Texts.describeHave(have.offered!!))
                .append(Component.literal(" "))
                .append(
                    Texts.button(
                        label = "confirm",
                        command = "/poketrade confirm ${match.id}",
                        hover = "Ask $counterparty to open Cobblemon's trade screen",
                    ),
                )
                .append(Component.literal(" "))
                .append(
                    Texts.button(
                        label = "dismiss",
                        command = "/poketrade dismiss ${match.id}",
                        hover = "Dismiss this match",
                        colour = ChatFormatting.RED,
                    ),
                )
            Notifier.chat(player, row)
        }
        return matches.size
    }

    fun cancelListing(player: ServerPlayer, rawId: String): Int {
        val id = ShortIdGenerator.normalize(rawId)
        val listing = book.listing(id)

        if (listing == null || listing.playerUuid != player.stringUUID) {
            // Same message either way, so this cannot be used to probe whether
            // another player's listing id exists.
            Notifier.chat(player, Texts.failure("You have no listing #$id."))
            return 0
        }
        if (!listing.status.isOpen) {
            Notifier.chat(player, Texts.failure("Listing #$id is already closed."))
            return 0
        }

        book.close(id, ListingStatus.CANCELLED)
        Notifier.chat(player, Texts.success("Cancelled listing #$id."))
        save(force = false)
        return 1
    }

    fun dismissMatch(player: ServerPlayer, rawId: String): Int {
        val id = ShortIdGenerator.normalize(rawId)
        val match = book.match(id)
        if (match == null || !match.involves(player.stringUUID)) {
            Notifier.chat(player, Texts.failure("No pending match #$id."))
            return 0
        }
        book.removeMatch(id)
        Notifier.chat(
            player,
            Texts.success("Dismissed match #$id. Your listings are still active."),
        )
        save(force = false)
        return 1
    }

    // -------------------------------------------------------------- matching

    /**
     * Looks for counterparties to a freshly created listing and surfaces the
     * best one to both players.
     *
     * Only the top candidate is surfaced. Firing a notification for every
     * possible pairing would train players to ignore the notifications, which
     * would defeat the purpose; the runner-up count is mentioned instead, and
     * the rest stay on the book for later.
     */
    private fun surfaceMatchesFor(listing: Listing, now: Long) {
        val opposite = book.activeListings(listing.side.opposite, now)
        val candidates = MatchEngine.findMatches(listing, opposite, now)
        if (candidates.isEmpty()) return

        // Skip pairings the two players are already looking at.
        val best = candidates.firstOrNull { !book.hasActiveMatchFor(it.want.id, it.have.id, now) }
            ?: return

        val match = PendingMatch(
            id = book.newMatchId(),
            wantListingId = best.want.id,
            haveListingId = best.have.id,
            wantPlayerUuid = best.want.playerUuid,
            havePlayerUuid = best.have.playerUuid,
            createdAt = now,
            expiresAt = now + config.matchConfirmTimeoutMillis,
            score = best.score,
        )
        book.put(match)

        notifyMatch(match, best, otherCandidates = candidates.size - 1)
        announceMatch(match, best)
    }

    private fun notifyMatch(match: PendingMatch, candidate: MatchCandidate, otherCandidates: Int) {
        val want = candidate.want
        val have = candidate.have
        val confirmCommand = "/poketrade confirm ${match.id}"

        val wanter = Notifier.online(server, match.wantPlayerUuid)
        val haver = Notifier.online(server, match.havePlayerUuid)

        // Pulled out once: MatchCandidate's own invariants guarantee these are
        // present, and a local keeps the null assertion to a single place.
        val offered = have.offered!!
        val criteria = want.criteria!!

        wanter?.let { player ->
            val body = Component.empty()
                .append(Component.literal("Match for your want "))
                .append(Texts.listingId(want.id))
                .append(Component.literal(" - "))
                .append(Component.literal(have.playerName).withStyle(ChatFormatting.AQUA))
                .append(Texts.reputationBadge(ledger.completedTrades(match.havePlayerUuid)))
                .append(Component.literal(" has "))
                .append(Texts.describeHave(offered))
            have.seekingName?.let { body.append(Texts.muted(" and is looking for $it")) }
            Notifier.chat(player, Texts.info(body))
            sendConfirmLine(player, confirmCommand, have.playerName, otherCandidates)

            if (config.showTitleOnMatch) {
                Notifier.title(
                    player,
                    Component.literal("Trade match!").withStyle(ChatFormatting.AQUA),
                    Texts.describeHave(offered),
                )
            }
            Notifier.chime(player)
        }

        haver?.let { player ->
            val body = Component.empty()
                .append(Component.literal("Your listing "))
                .append(Texts.listingId(have.id))
                .append(Component.literal(" matches what "))
                .append(Component.literal(want.playerName).withStyle(ChatFormatting.AQUA))
                .append(Texts.reputationBadge(ledger.completedTrades(match.wantPlayerUuid)))
                .append(Component.literal(" is looking for: "))
                .append(Texts.describeWant(criteria))
            Notifier.chat(player, Texts.info(body))
            sendConfirmLine(player, confirmCommand, want.playerName, otherCandidates)

            if (config.showTitleOnMatch) {
                Notifier.title(
                    player,
                    Component.literal("Trade match!").withStyle(ChatFormatting.AQUA),
                    Texts.describeWant(criteria),
                )
            }
            Notifier.chime(player)
        }
    }

    private fun sendConfirmLine(
        player: ServerPlayer,
        confirmCommand: String,
        counterparty: String,
        otherCandidates: Int,
    ) {
        val line = Component.empty()
            .append(
                Texts.button(
                    label = "Confirm trade",
                    command = confirmCommand,
                    hover = "Ask $counterparty to open Cobblemon's trade screen",
                ),
            )
            .append(
                Texts.muted(
                    " - opens Cobblemon's own trade screen. You both need to be near each other.",
                ),
            )
        Notifier.chat(player, line)

        if (otherCandidates > 0) {
            Notifier.chat(
                player,
                Texts.muted("  ($otherCandidates other possible match(es) are still on the book.)"),
            )
        }
    }

    // ---------------------------------------------------------- confirmation

    /**
     * Confirms a match: re-validates both sides and then hands over to
     * Cobblemon's trade request flow.
     *
     * The re-validation here is the reason the listing stores a Pokemon UUID.
     * Between listing and confirming, the offered Pokemon may have been traded,
     * released, evolved into something else, or marked untradeable. Rather than
     * letting the other player find out at the trade screen, the listing is
     * closed and both sides are told plainly.
     */
    fun confirmMatch(player: ServerPlayer, rawId: String): Int {
        val now = now()
        val id = ShortIdGenerator.normalize(rawId)
        val match = book.match(id)

        if (match == null || !match.involves(player.stringUUID)) {
            Notifier.chat(player, Texts.failure("No pending match #$id."))
            return 0
        }
        if (!match.isActiveAt(now)) {
            book.removeMatch(id)
            Notifier.chat(player, Texts.failure("Match #$id has expired."))
            return 0
        }

        val want = book.listing(match.wantListingId)
        val have = book.listing(match.haveListingId)
        if (want == null || have == null || !want.isActiveAt(now) || !have.isActiveAt(now)) {
            book.removeMatch(id)
            Notifier.chat(player, Texts.failure("One of the listings behind match #$id is no longer active."))
            save(force = false)
            return 0
        }

        val counterpartUuid = match.counterpartOf(player.stringUUID) ?: return 0
        val counterpart = Notifier.online(server, counterpartUuid)
        if (counterpart == null) {
            Notifier.chat(
                player,
                Texts.failure(
                    "The other player is offline right now. The match stays open for " +
                        "${Texts.formatDuration(match.expiresAt - now)}.",
                ),
            )
            return 0
        }

        // Whoever owns the offered Pokemon has to still own it.
        val owner = if (match.havePlayerUuid == player.stringUUID) player else counterpart
        val pokemonUuid = runCatching { UUID.fromString(have.offered!!.pokemonUuid) }.getOrNull()
        if (pokemonUuid == null) {
            invalidateHaveListing(have, owner, player, "its stored reference is unreadable")
            book.removeMatch(id)
            save(force = false)
            return 0
        }

        when (val located = PokemonLocator.revalidate(owner, pokemonUuid, config.allowPcListings)) {
            is LocateResult.Failed -> {
                invalidateHaveListing(have, owner, player, describeRevalidationFailure(located))
                book.removeMatch(id)
                save(force = false)
                return 0
            }

            is LocateResult.Found -> {
                // Cobblemon's trade screen only exchanges party Pokemon, so stop
                // here with a clear instruction rather than opening a trade that
                // cannot be completed.
                if (!located.location.inParty) {
                    Notifier.chat(
                        owner,
                        Texts.failure(
                            "Move ${have.offered!!.speciesName} into your party before confirming - " +
                                "Cobblemon's trade screen can only exchange party Pokemon. " +
                                "It is currently in your ${located.location.description}.",
                        ),
                    )
                    if (owner !== player) {
                        Notifier.chat(
                            player,
                            Texts.info(
                                "${owner.gameProfile.name} needs to move that Pokemon into their party first - " +
                                    "they have been told.",
                            ),
                        )
                    }
                    return 0
                }
            }
        }

        // Everything checks out: hand over to Cobblemon.
        return openNativeTrade(player, counterpart, match, id)
    }

    /**
     * Sends Cobblemon's own trade request.
     *
     * We intentionally do *not* pre-populate the offers. `ActiveTrade` does
     * expose `updateOffer`, so forcing both Pokemon onto the table is
     * technically possible - but the client's trade screen drives its own
     * selection state, so doing that desyncs what a player sees from what the
     * server thinks is offered. On a screen whose entire job is letting someone
     * verify a trade before accepting it, that is the one bug worth never
     * risking. Both players pick their own Pokemon; the match notification tells
     * them exactly which one to look for.
     */
    private fun openNativeTrade(
        initiator: ServerPlayer,
        target: ServerPlayer,
        match: PendingMatch,
        matchId: String,
    ): Int {
        val request = TradeManager.TradeRequest(
            sender = initiator,
            receiver = target,
            expiryTime = config.nativeTradeRequestExpirySeconds,
        )

        // sendRequest applies Cobblemon's own rules - proximity, whether either
        // player is busy or already trading - and messages the sender itself when
        // it refuses, so we only add the hint it cannot know about.
        val sent = TradeManager.sendRequest(request)
        if (!sent) {
            Notifier.chat(
                initiator,
                Texts.failure(
                    "Cobblemon would not open the trade. You usually need to be standing near " +
                        "${target.gameProfile.name}, and neither of you can be in a battle or another trade.",
                ),
            )
            return 0
        }

        maybeSendAntiScamReminder(initiator)

        val have = book.listing(match.haveListingId)
        Notifier.chat(
            initiator,
            Texts.success(
                "Trade request sent to ${target.gameProfile.name}. " +
                    "Once they accept, pick your Pokemon in the trade screen and check theirs before accepting.",
            ),
        )
        have?.offered?.let { offered ->
            val forInitiator = match.havePlayerUuid == initiator.stringUUID
            Notifier.chat(
                initiator,
                Texts.muted(
                    if (forInitiator) {
                        "  You are offering ${offered.speciesName}" +
                            (offered.nickname?.let { " \"$it\"" } ?: "") + "."
                    } else {
                        "  Look for ${offered.speciesName}" +
                            (offered.nickname?.let { " \"$it\"" } ?: "") +
                            " (${offered.ivSpread()}) on their side."
                    },
                ),
            )
        }

        // The match has done its job; the trade itself is Cobblemon's business
        // now. Listings stay open until a completed trade closes them, so a
        // declined or abandoned trade leaves both players where they were.
        book.removeMatch(matchId)
        save(force = false)
        return 1
    }

    private fun describeRevalidationFailure(failed: LocateResult.Failed): String = when (failed.reason) {
        LocateFailure.NOT_OWNED -> "it is no longer in their party or PC"
        LocateFailure.NOT_TRADEABLE -> "it has been marked untradeable"
        LocateFailure.PC_LISTINGS_DISABLED -> "PC listings are disabled on this server"
        else -> failed.detail ?: "it could not be verified"
    }

    /** Closes a HAVE listing that failed re-validation and tells both parties why. */
    private fun invalidateHaveListing(
        listing: Listing,
        owner: ServerPlayer,
        confirmer: ServerPlayer,
        reason: String,
    ) {
        book.close(listing.id, ListingStatus.INVALIDATED)

        Notifier.chat(
            owner,
            Texts.failure(
                "Listing #${listing.id} (${listing.offered?.speciesName}) has been cancelled because $reason.",
            ),
        )
        if (confirmer !== owner) {
            Notifier.chat(
                confirmer,
                Texts.failure(
                    "That trade cannot go ahead: ${listing.offered?.speciesName} is no longer available " +
                        "($reason). The listing has been removed.",
                ),
            )
        }
    }

    /** Shows the safety notice once per player, on their first confirmed match. */
    private fun maybeSendAntiScamReminder(player: ServerPlayer) {
        if (!config.antiScamReminder) return
        val firstTime = ledger.markAntiScamReminderSeen(player.stringUUID, player.gameProfile.name)
        if (firstTime) {
            Notifier.chat(player, Texts.antiScamReminder())
        }
    }

    // --------------------------------------------------------------- expiry

    private fun expireListings(now: Long) {
        val expired = book.expireDueListings(now)
        for (listing in expired) {
            val owner = Notifier.online(server, listing.playerUuid) ?: continue
            val what = when (listing.side) {
                ListingSide.WANT -> listing.criteria?.speciesName ?: listing.speciesName
                ListingSide.HAVE -> listing.offered?.speciesName ?: listing.speciesName
            }
            Notifier.chat(
                owner,
                Texts.info(
                    Component.literal("Your ")
                        .append(Texts.sideLabel(listing.side))
                        .append(Component.literal(" listing "))
                        .append(Texts.listingId(listing.id))
                        .append(Component.literal(" ($what) expired without a match.")),
                ),
            )
        }
    }

    private fun expireMatches(now: Long) {
        val expired = book.expireDueMatches(now)
        for (match in expired) {
            listOf(match.wantPlayerUuid, match.havePlayerUuid).forEach { uuid ->
                Notifier.online(server, uuid)?.let { player ->
                    Notifier.chat(
                        player,
                        Texts.muted(
                            "[Trade Exchange] Match #${match.id} expired without confirmation. " +
                                "Your listings are still active.",
                        ),
                    )
                }
            }
        }
    }

    // ------------------------------------------------------- trade completion

    /**
     * Reacts to Cobblemon reporting a finished trade.
     *
     * Hooking the game's own event rather than our confirmation flow means the
     * counter and the listing cleanup are correct even for trades arranged
     * entirely outside this addon - and it means a listing whose Pokemon was
     * traded away face-to-face stops haunting the book.
     */
    fun onTradeCompleted(event: TradeEvent.Post) {
        val now = now()
        val participants = listOf(event.tradeParticipant1, event.tradeParticipant2)

        for (participant in participants) {
            ledger.recordCompletedTrade(
                playerUuid = participant.uuid.toString(),
                playerName = participant.name.string,
                at = now,
            )
        }

        // Either traded Pokemon has changed hands, so any open listing pointing
        // at it is void. Both are handled without caring which side gave which,
        // so this stays correct regardless of the event's argument order.
        val tradedUuids = listOf(
            event.tradeParticipant1Pokemon.uuid.toString(),
            event.tradeParticipant2Pokemon.uuid.toString(),
        )
        for (pokemonUuid in tradedUuids) {
            for (listing in book.activeListingsForPokemon(pokemonUuid, now)) {
                book.close(listing.id, ListingStatus.FULFILLED)
                Notifier.online(server, listing.playerUuid)?.let { player ->
                    Notifier.chat(
                        player,
                        Texts.success(
                            "Listing #${listing.id} (${listing.offered?.speciesName}) " +
                                "closed - that Pokemon has been traded.",
                        ),
                    )
                }
            }
        }

        save(force = false)
    }

    // ---------------------------------------------------------------- config

    fun updateConfig(mutator: (TradeExchangeConfig) -> TradeExchangeConfig): TradeExchangeConfig {
        config = mutator(config).sanitized()
        runCatching { TradeExchangeConfig.save(configPath, config) }.onFailure {
            TradeExchange.LOGGER.error("Could not save config to {}", configPath, it)
        }
        return config
    }

    // --------------------------------------------------------------- webhook

    private fun announceNewListing(listing: Listing) {
        if (!config.webhookEnabled || !config.webhookOnNewListing) return

        val description = when (listing.side) {
            ListingSide.WANT -> "**${listing.playerName}** is looking for **${listing.speciesName}**"
            ListingSide.HAVE -> "**${listing.playerName}** is offering **${listing.speciesName}**"
        }

        val fields = ArrayList<Pair<String, String>>()
        listing.criteria?.let { criteria ->
            criteria.requireShiny?.let { fields.add("Shiny" to if (it) "required" else "excluded") }
            criteria.natureName?.let { fields.add("Nature" to it) }
            criteria.minIvs?.let { fields.add("Minimum IVs" to "$it in every stat") }
            criteria.offeringName?.let { fields.add("Offering" to it) }
        }
        listing.offered?.let { offered ->
            fields.add("Level" to offered.level.toString())
            if (offered.shiny) fields.add("Shiny" to "yes")
            offered.natureName?.let { fields.add("Nature" to it) }
            fields.add("IVs" to offered.ivSpread())
        }
        listing.seekingName?.let { fields.add("Wants in return" to it) }
        fields.add("Listing" to "#${listing.id}")

        webhook.enqueue(
            url = config.discordWebhookUrl,
            payload = DiscordWebhook.embedPayload(
                title = if (listing.side == ListingSide.WANT) "New want listing" else "New offer",
                description = description,
                colour = DiscordWebhook.COLOUR_NEW_LISTING,
                fields = fields,
            ),
            description = "new listing #${listing.id}",
        )
    }

    private fun announceMatch(match: PendingMatch, candidate: MatchCandidate) {
        if (!config.webhookEnabled || !config.webhookOnMatch) return

        val offered = candidate.have.offered!!
        webhook.enqueue(
            url = config.discordWebhookUrl,
            payload = DiscordWebhook.embedPayload(
                title = "Trade match found",
                description = "**${candidate.want.playerName}** and **${candidate.have.playerName}** " +
                    "have been matched on **${offered.speciesName}**.",
                colour = DiscordWebhook.COLOUR_MATCH,
                fields = listOf(
                    "Pokemon" to buildString {
                        if (offered.shiny) append("Shiny ")
                        append(offered.speciesName)
                        append(" (Lv${offered.level})")
                    },
                    "IVs" to offered.ivSpread(),
                    "Match" to "#${match.id}",
                ),
            ),
            description = "match #${match.id}",
        )
    }

    fun sendWebhookTest(): Boolean {
        if (!config.webhookEnabled) return false
        return webhook.enqueue(
            url = config.discordWebhookUrl,
            payload = DiscordWebhook.embedPayload(
                title = "Trade Exchange connected",
                description = "This channel will receive new listings and matches from " +
                    "`${server.motd.ifBlank { "this Minecraft server" }}`.",
                colour = DiscordWebhook.COLOUR_NEW_LISTING,
            ),
            description = "webhook test",
        )
    }

    private fun now(): Long = System.currentTimeMillis()

    companion object {
        /** Five seconds. Expiry does not need to be tighter than that. */
        private const val MAINTENANCE_INTERVAL_TICKS = 100
    }
}
