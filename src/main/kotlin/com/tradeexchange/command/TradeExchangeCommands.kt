/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.command

import com.mojang.brigadier.Command
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.BoolArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.suggestion.SuggestionProvider
import com.tradeexchange.TradeExchange
import com.tradeexchange.domain.ListingSide
import com.tradeexchange.domain.ListingStatus
import com.tradeexchange.domain.SpeciesAliases
import com.tradeexchange.domain.StatId
import com.tradeexchange.domain.WantCriteria
import com.tradeexchange.integration.LocateFailure
import com.tradeexchange.integration.LocateResult
import com.tradeexchange.integration.NatureIndex
import com.tradeexchange.integration.PokemonLocation
import com.tradeexchange.integration.PokemonLocator
import com.tradeexchange.integration.SpeciesIndex
import com.tradeexchange.integration.toSnapshot
import com.tradeexchange.notify.DiscordWebhook
import com.tradeexchange.notify.Notifier
import com.tradeexchange.service.TradeExchangeService
import com.tradeexchange.ui.Texts
import net.minecraft.ChatFormatting
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands.argument
import net.minecraft.commands.Commands.literal
import net.minecraft.commands.SharedSuggestionProvider
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer

/**
 * The whole Brigadier tree.
 *
 * Two conventions run through this file:
 *
 *  - **Optional arguments are positional chains.** Brigadier has no notion of
 *    named optional arguments, so `/pokewant <species> [shiny] [min_ivs]
 *    [nature] [offering]` is built as a nested chain where every node is
 *    executable. Each handler reads whichever arguments happen to be present.
 *  - **No colons in typed arguments.** Brigadier's unquoted string reader
 *    rejects `:`, so PC references are entered as `/pokehave pc <box> <slot>`
 *    rather than `pc:1:14`. The colon form still exists internally, where it is
 *    stored and displayed but never parsed out of chat.
 */
object TradeExchangeCommands {

    private const val ADMIN_PERMISSION_LEVEL = 2

    fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
        registerPokeWant(dispatcher)
        registerPokeHave(dispatcher)
        registerPokeTrade(dispatcher)
        registerTradeExchange(dispatcher)
    }

    // ------------------------------------------------------------- /pokewant

    private fun registerPokeWant(dispatcher: CommandDispatcher<CommandSourceStack>) {
        dispatcher.register(
            literal("pokewant")
                .executes { context -> showWantHelp(context); Command.SINGLE_SUCCESS }
                .then(
                    literal("list").executes { context ->
                        service()?.showListings(context.source.playerOrException) ?: 0
                    },
                )
                .then(
                    literal("cancel").then(
                        argument("id", StringArgumentType.word())
                            .suggests(ownListingIds())
                            .executes { context ->
                                val player = context.source.playerOrException
                                service()?.cancelListing(player, StringArgumentType.getString(context, "id")) ?: 0
                            },
                    ),
                )
                .then(
                    argument("species", StringArgumentType.string())
                        .suggests(speciesSuggestions())
                        .executes { createWant(it) }
                        .then(
                            argument("shiny", BoolArgumentType.bool())
                                .executes { createWant(it) }
                                .then(
                                    argument("min_ivs", IntegerArgumentType.integer(0, StatId.MAX_IV))
                                        .executes { createWant(it) }
                                        .then(
                                            argument("nature", StringArgumentType.word())
                                                .suggests(natureSuggestions())
                                                .executes { createWant(it) }
                                                .then(
                                                    argument("offering", StringArgumentType.string())
                                                        .suggests(speciesSuggestions())
                                                        .executes { createWant(it) },
                                                ),
                                        ),
                                ),
                        ),
                ),
        )
    }

    private fun createWant(context: CommandContext<CommandSourceStack>): Int {
        val player = context.source.playerOrException
        val service = service() ?: return 0

        val rawSpecies = StringArgumentType.getString(context, "species")
        val species = SpeciesIndex.resolve(rawSpecies)
        if (species == null) {
            Notifier.chat(
                player,
                Texts.failure("Unknown species \"$rawSpecies\". ${SpeciesIndex.explainUnknown(rawSpecies)}"),
            )
            return 0
        }

        val natureInput = context.optionalString("nature")
        val nature = natureInput?.let { NatureIndex.resolve(it) }
        if (natureInput != null && nature == null) {
            Notifier.chat(
                player,
                Texts.failure(
                    "Unknown nature \"$natureInput\". " +
                        "Try one of: ${NatureIndex.suggestions("", limit = 6).joinToString(", ")}, ...",
                ),
            )
            return 0
        }

        val offeringInput = context.optionalString("offering")
        val offering = offeringInput?.let { SpeciesIndex.resolve(it) }
        if (offeringInput != null && offering == null) {
            Notifier.chat(
                player,
                Texts.failure(
                    "Unknown species \"$offeringInput\" for what you are offering. " +
                        SpeciesIndex.explainUnknown(offeringInput),
                ),
            )
            return 0
        }

        val criteria = WantCriteria(
            speciesKey = SpeciesAliases.normalize(species.name),
            speciesName = species.name,
            requireShiny = context.optionalBool("shiny"),
            minIvs = context.optionalInt("min_ivs"),
            natureKey = nature?.let { NatureIndex.keyOf(it) },
            natureName = nature?.let { NatureIndex.displayNameFor(it) },
            offeringKey = offering?.let { SpeciesAliases.normalize(it.name) },
            offeringName = offering?.name,
        )

        return service.createWant(player, criteria)
    }

    private fun showWantHelp(context: CommandContext<CommandSourceStack>) {
        val source = context.source
        source.sendSystemMessage(Texts.info("Want listings - tell the server what you are looking for:"))
        source.sendSystemMessage(Texts.muted("  /pokewant <species> [shiny] [min_ivs] [nature] [offering]"))
        source.sendSystemMessage(Texts.muted("  /pokewant list            - your active listings"))
        source.sendSystemMessage(Texts.muted("  /pokewant cancel <id>     - remove one"))
        source.sendSystemMessage(
            Texts.muted("  min_ivs is a floor every one of the six IVs must meet, e.g. 25 means 25+ in all stats."),
        )
    }

    // ------------------------------------------------------------- /pokehave

    private fun registerPokeHave(dispatcher: CommandDispatcher<CommandSourceStack>) {
        dispatcher.register(
            literal("pokehave")
                .executes { context -> showOwnedPokemon(context.source.playerOrException) }
                .then(
                    literal("list").executes { context ->
                        service()?.showListings(context.source.playerOrException) ?: 0
                    },
                )
                .then(
                    literal("cancel").then(
                        argument("id", StringArgumentType.word())
                            .suggests(ownListingIds())
                            .executes { context ->
                                val player = context.source.playerOrException
                                service()?.cancelListing(player, StringArgumentType.getString(context, "id")) ?: 0
                            },
                    ),
                )
                // /pokehave pc <box> <slot> [seeking]
                .then(
                    literal("pc").then(
                        argument("box", IntegerArgumentType.integer(1))
                            .then(
                                argument("slot", IntegerArgumentType.integer(1))
                                    .executes { context -> createHaveFromPc(context) }
                                    .then(
                                        argument("seeking", StringArgumentType.string())
                                            .suggests(speciesSuggestions())
                                            .executes { context -> createHaveFromPc(context) },
                                    ),
                            ),
                    ),
                )
                // /pokehave uuid <uuid> [seeking]
                .then(
                    literal("uuid").then(
                        argument("uuid", StringArgumentType.word())
                            .executes { context -> createHaveFromUuid(context) }
                            .then(
                                argument("seeking", StringArgumentType.string())
                                    .suggests(speciesSuggestions())
                                    .executes { context -> createHaveFromUuid(context) },
                            ),
                    ),
                )
                // /pokehave <party slot> [seeking]
                .then(
                    argument("slot", IntegerArgumentType.integer(1, PARTY_SLOTS))
                        .executes { context -> createHaveFromParty(context) }
                        .then(
                            argument("seeking", StringArgumentType.string())
                                .suggests(speciesSuggestions())
                                .executes { context -> createHaveFromParty(context) },
                        ),
                ),
        )
    }

    private fun createHaveFromParty(context: CommandContext<CommandSourceStack>): Int {
        val player = context.source.playerOrException
        val service = service() ?: return 0
        val slot = IntegerArgumentType.getInteger(context, "slot")
        return finishHave(context, player, PokemonLocatorFacade.party(player, slot, service))
    }

    private fun createHaveFromPc(context: CommandContext<CommandSourceStack>): Int {
        val player = context.source.playerOrException
        val service = service() ?: return 0
        val box = IntegerArgumentType.getInteger(context, "box")
        val slot = IntegerArgumentType.getInteger(context, "slot")
        return finishHave(context, player, PokemonLocatorFacade.pc(player, box, slot, service))
    }

    private fun createHaveFromUuid(context: CommandContext<CommandSourceStack>): Int {
        val player = context.source.playerOrException
        val service = service() ?: return 0
        val raw = StringArgumentType.getString(context, "uuid")
        return finishHave(context, player, PokemonLocatorFacade.reference(player, raw, service))
    }

    /** Shared tail: report a locate failure, or hand the location to the service. */
    private fun finishHave(
        context: CommandContext<CommandSourceStack>,
        player: ServerPlayer,
        result: LocateResult,
    ): Int {
        val service = service() ?: return 0

        val location = when (result) {
            is LocateResult.Failed -> {
                Notifier.chat(player, Texts.failure(describeLocateFailure(result)))
                return 0
            }
            is LocateResult.Found -> result.location
        }

        val seekingInput = context.optionalString("seeking")
        val seeking = seekingInput?.let { SpeciesIndex.resolve(it) }
        if (seekingInput != null && seeking == null) {
            Notifier.chat(
                player,
                Texts.failure(
                    "Unknown species \"$seekingInput\". ${SpeciesIndex.explainUnknown(seekingInput)}",
                ),
            )
            return 0
        }

        return service.createHave(
            player = player,
            location = location,
            seekingKey = seeking?.let { SpeciesAliases.normalize(it.name) },
            seekingName = seeking?.name,
        )
    }

    private fun describeLocateFailure(failed: LocateResult.Failed): String = when (failed.reason) {
        LocateFailure.EMPTY_SLOT -> failed.detail ?: "That slot is empty."
        LocateFailure.OUT_OF_RANGE -> failed.detail ?: "That slot does not exist."
        LocateFailure.NOT_OWNED -> "You do not own that Pokemon."
        LocateFailure.NOT_TRADEABLE -> "That Pokemon is marked as untradeable and cannot be listed."
        LocateFailure.PC_LISTINGS_DISABLED -> "This server only allows listing Pokemon from your party."
        LocateFailure.MALFORMED_REFERENCE ->
            failed.detail ?: "Use /pokehave <party slot>, /pokehave pc <box> <slot>, or /pokehave uuid <uuid>."
    }

    /** `/pokehave` with no arguments: a clickable index of everything listable. */
    private fun showOwnedPokemon(player: ServerPlayer): Int {
        val service = service() ?: return 0
        val owned = PokemonLocatorFacade.all(player, service)

        if (owned.isEmpty()) {
            Notifier.chat(player, Texts.info("You have no Pokemon to list yet."))
            return 0
        }

        Notifier.chat(player, Texts.info("Click a Pokemon to offer it on the exchange:"))
        for (location in owned) {
            val pokemon = location.pokemon
            val command = if (location.inParty) {
                "/pokehave ${location.reference.removePrefix("party:")}"
            } else {
                val parts = location.reference.removePrefix("pc:").split(":")
                "/pokehave pc ${parts[0]} ${parts[1]}"
            }

            val row = Component.empty()
                .append(Texts.muted(location.description.padEnd(22)))
                .append(Component.literal(" "))
                .append(Texts.describeHave(pokemon.toSnapshot()))
                .append(Component.literal(" "))
                .append(
                    if (pokemon.tradeable) {
                        Texts.button("offer", command, "List ${pokemon.species.name} on the exchange")
                    } else {
                        Component.literal("[untradeable]").withStyle(ChatFormatting.DARK_GRAY)
                    },
                )
            Notifier.chat(player, row)
        }
        return owned.size
    }

    // ------------------------------------------------------------ /poketrade

    private fun registerPokeTrade(dispatcher: CommandDispatcher<CommandSourceStack>) {
        dispatcher.register(
            literal("poketrade")
                .executes { context ->
                    service()?.showPendingMatches(context.source.playerOrException) ?: 0
                }
                .then(
                    literal("confirm").then(
                        argument("id", StringArgumentType.word())
                            .suggests(ownMatchIds())
                            .executes { context ->
                                val player = context.source.playerOrException
                                service()?.confirmMatch(player, StringArgumentType.getString(context, "id")) ?: 0
                            },
                    ),
                )
                .then(
                    literal("dismiss").then(
                        argument("id", StringArgumentType.word())
                            .suggests(ownMatchIds())
                            .executes { context ->
                                val player = context.source.playerOrException
                                service()?.dismissMatch(player, StringArgumentType.getString(context, "id")) ?: 0
                            },
                    ),
                ),
        )
    }

    // ------------------------------------------------------- /tradeexchange

    private fun registerTradeExchange(dispatcher: CommandDispatcher<CommandSourceStack>) {
        dispatcher.register(
            literal("tradeexchange")
                .executes { context -> showOverview(context); Command.SINGLE_SUCCESS }
                .then(
                    literal("reputation")
                        .executes { context -> showReputation(context, null) }
                        .then(
                            argument("player", StringArgumentType.word())
                                .suggests(onlinePlayerNames())
                                .executes { context ->
                                    showReputation(context, StringArgumentType.getString(context, "player"))
                                },
                        ),
                )
                .then(
                    literal("config")
                        .requires { it.hasPermission(ADMIN_PERMISSION_LEVEL) }
                        .then(literal("show").executes { context -> showConfig(context) })
                        .then(
                            literal("expiry").then(
                                argument("hours", IntegerArgumentType.integer(1, 720))
                                    .executes { context ->
                                        val service = service() ?: return@executes 0
                                        val hours = IntegerArgumentType.getInteger(context, "hours")
                                        val updated = service.updateConfig { it.copy(listingExpiryHours = hours) }
                                        context.source.sendSuccess(
                                            {
                                                Texts.success(
                                                    "Listings now expire after ${updated.listingExpiryHours}h. " +
                                                        "Existing listings keep their original expiry.",
                                                )
                                            },
                                            true,
                                        )
                                        Command.SINGLE_SUCCESS
                                    },
                            ),
                        )
                        .then(
                            literal("webhook")
                                .then(
                                    literal("clear").executes { context ->
                                        val service = service() ?: return@executes 0
                                        service.updateConfig { it.copy(discordWebhookUrl = "") }
                                        context.source.sendSuccess(
                                            { Texts.success("Discord webhook disabled.") },
                                            true,
                                        )
                                        Command.SINGLE_SUCCESS
                                    },
                                )
                                .then(
                                    literal("test").executes { context ->
                                        val service = service() ?: return@executes 0
                                        val queued = service.sendWebhookTest()
                                        context.source.sendSuccess(
                                            {
                                                if (queued) {
                                                    Texts.success("Test message queued.")
                                                } else {
                                                    Texts.failure("No webhook configured, or the URL was rejected.")
                                                }
                                            },
                                            false,
                                        )
                                        if (queued) Command.SINGLE_SUCCESS else 0
                                    },
                                )
                                .then(
                                    argument("url", StringArgumentType.greedyString())
                                        .executes { context ->
                                            val service = service() ?: return@executes 0
                                            val url = StringArgumentType.getString(context, "url").trim()

                                            if (!DiscordWebhook.isPlausibleWebhookUrl(url)) {
                                                context.source.sendFailure(
                                                    Texts.failure(
                                                        "That does not look like a Discord webhook URL. " +
                                                            "It must be an https:// URL on discord.com.",
                                                    ),
                                                )
                                                return@executes 0
                                            }

                                            service.updateConfig { it.copy(discordWebhookUrl = url) }
                                            // Never echo the URL: it is a bearer
                                            // credential, and command output can be
                                            // logged or visible over someone's shoulder.
                                            context.source.sendSuccess(
                                                {
                                                    Texts.success(
                                                        "Discord webhook saved. " +
                                                            "Run /tradeexchange config webhook test to check it.",
                                                    )
                                                },
                                                false,
                                            )
                                            Command.SINGLE_SUCCESS
                                        },
                                ),
                        ),
                )
                .then(
                    literal("admin")
                        .requires { it.hasPermission(ADMIN_PERMISSION_LEVEL) }
                        .then(
                            literal("remove").then(
                                argument("id", StringArgumentType.word())
                                    .executes { context -> adminRemove(context) },
                            ),
                        )
                        .then(literal("report").executes { context -> adminReport(context) }),
                ),
        )
    }

    private fun showOverview(context: CommandContext<CommandSourceStack>) {
        val source = context.source
        source.sendSystemMessage(Texts.info("Cobblemon Trade Exchange"))
        source.sendSystemMessage(Texts.muted("  /pokewant <species> [shiny] [min_ivs] [nature] [offering]"))
        source.sendSystemMessage(Texts.muted("  /pokehave                 - list what you own, click to offer"))
        source.sendSystemMessage(Texts.muted("  /pokehave <party slot> [seeking]"))
        source.sendSystemMessage(Texts.muted("  /pokehave pc <box> <slot> [seeking]"))
        source.sendSystemMessage(Texts.muted("  /poketrade                - pending matches"))
        source.sendSystemMessage(Texts.muted("  /tradeexchange reputation [player]"))
        if (source.hasPermission(ADMIN_PERMISSION_LEVEL)) {
            source.sendSystemMessage(Texts.muted("  /tradeexchange config show | expiry <hours> | webhook ..."))
            source.sendSystemMessage(Texts.muted("  /tradeexchange admin remove <id> | report"))
        }
    }

    private fun showConfig(context: CommandContext<CommandSourceStack>): Int {
        val service = service() ?: return 0
        val config = service.config
        val source = context.source
        source.sendSystemMessage(Texts.info("Trade Exchange configuration:"))
        source.sendSystemMessage(Texts.muted("  listing expiry:        ${config.listingExpiryHours}h"))
        source.sendSystemMessage(Texts.muted("  max listings/player:   ${config.maxActiveListingsPerPlayer}"))
        source.sendSystemMessage(Texts.muted("  match confirm window:  ${config.matchConfirmTimeoutMinutes}m"))
        source.sendSystemMessage(Texts.muted("  PC listings allowed:   ${config.allowPcListings}"))
        source.sendSystemMessage(Texts.muted("  title on match:        ${config.showTitleOnMatch}"))
        source.sendSystemMessage(Texts.muted("  anti-scam reminder:    ${config.antiScamReminder}"))
        // Presence only - see the note in the webhook setter.
        source.sendSystemMessage(
            Texts.muted("  discord webhook:       ${if (config.webhookEnabled) "configured" else "not set"}"),
        )
        return Command.SINGLE_SUCCESS
    }

    private fun showReputation(context: CommandContext<CommandSourceStack>, targetName: String?): Int {
        val service = service() ?: return 0
        val source = context.source

        val target = if (targetName == null) {
            source.player ?: run {
                source.sendFailure(Texts.failure("Name a player: /tradeexchange reputation <player>"))
                return 0
            }
        } else {
            source.server.playerList.getPlayerByName(targetName) ?: run {
                source.sendFailure(Texts.failure("No online player called \"$targetName\"."))
                return 0
            }
        }

        val completed = service.ledger.completedTrades(target.stringUUID)
        source.sendSystemMessage(
            Texts.info(
                Component.literal(target.gameProfile.name).withStyle(ChatFormatting.AQUA)
                    .append(Texts.reputationBadge(completed)),
            ),
        )
        return Command.SINGLE_SUCCESS
    }

    private fun adminRemove(context: CommandContext<CommandSourceStack>): Int {
        val service = service() ?: return 0
        val id = StringArgumentType.getString(context, "id")
        val listing = service.book.listing(id)

        if (listing == null) {
            context.source.sendFailure(Texts.failure("No listing #${id.uppercase()}."))
            return 0
        }

        val closed = service.book.close(listing.id, ListingStatus.CANCELLED)
        if (closed == null) {
            context.source.sendFailure(Texts.failure("Listing #${listing.id} was already closed."))
            return 0
        }
        service.save(force = true)

        context.source.sendSuccess(
            { Texts.success("Removed listing #${listing.id} by ${listing.playerName}.") },
            true,
        )
        // Tell the owner, so a removal never looks like the listing silently vanished.
        Notifier.online(context.source.server, listing.playerUuid)?.let { owner ->
            Notifier.chat(
                owner,
                Texts.failure("An admin removed your listing #${listing.id} (${listing.speciesName})."),
            )
        }
        return Command.SINGLE_SUCCESS
    }

    private fun adminReport(context: CommandContext<CommandSourceStack>): Int {
        val service = service() ?: return 0
        val now = System.currentTimeMillis()
        val summary = service.book.summary(now)
        val source = context.source

        source.sendSystemMessage(Texts.info("Trade Exchange report:"))
        source.sendSystemMessage(Texts.muted("  active wants:     ${summary.activeWants}"))
        source.sendSystemMessage(Texts.muted("  active offers:    ${summary.activeHaves}"))
        source.sendSystemMessage(Texts.muted("  pending matches:  ${summary.pendingMatches}"))
        source.sendSystemMessage(Texts.muted("  closed (retained): ${summary.closedListings}"))
        source.sendSystemMessage(Texts.muted("  rows tracked:     ${summary.totalTracked}"))
        source.sendSystemMessage(Texts.muted("  species indexed:  ${SpeciesIndex.indexedSpecies}"))
        source.sendSystemMessage(Texts.muted("  species aliases:  ${SpeciesAliases.aliasCount}"))

        val leaders = service.ledger.leaderboard(limit = 5)
        if (leaders.isNotEmpty()) {
            source.sendSystemMessage(Texts.info("Most completed trades:"))
            leaders.forEach { record ->
                source.sendSystemMessage(
                    Texts.muted("  ${record.playerName}: ${record.completedTrades}"),
                )
            }
        }

        // The busiest species, which is the number that tells an admin what
        // their economy actually revolves around.
        val demand = service.book.activeListings(ListingSide.WANT, now)
            .groupingBy { it.speciesName }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(5)
        if (demand.isNotEmpty()) {
            source.sendSystemMessage(Texts.info("Most wanted:"))
            demand.forEach { (species, count) ->
                source.sendSystemMessage(Texts.muted("  $species: $count"))
            }
        }
        return Command.SINGLE_SUCCESS
    }

    // ----------------------------------------------------------- suggestions

    private fun speciesSuggestions(): SuggestionProvider<CommandSourceStack> =
        SuggestionProvider { context, builder ->
            val partial = builder.remaining
            SharedSuggestionProvider.suggest(
                SpeciesIndex.suggestions(partial).map { typeable(it) },
                builder,
            )
        }

    private fun natureSuggestions(): SuggestionProvider<CommandSourceStack> =
        SuggestionProvider { _, builder ->
            SharedSuggestionProvider.suggest(NatureIndex.suggestions(builder.remaining), builder)
        }

    private fun ownListingIds(): SuggestionProvider<CommandSourceStack> =
        SuggestionProvider { context, builder ->
            val service = service()
            val player = context.source.player
            val ids = if (service == null || player == null) {
                emptyList()
            } else {
                service.book
                    .listingsOf(player.stringUUID, activeOnly = true, now = System.currentTimeMillis())
                    .map { it.id }
            }
            SharedSuggestionProvider.suggest(ids, builder)
        }

    private fun ownMatchIds(): SuggestionProvider<CommandSourceStack> =
        SuggestionProvider { context, builder ->
            val service = service()
            val player = context.source.player
            val ids = if (service == null || player == null) {
                emptyList()
            } else {
                service.book
                    .activeMatchesFor(player.stringUUID, System.currentTimeMillis())
                    .map { it.id }
            }
            SharedSuggestionProvider.suggest(ids, builder)
        }

    private fun onlinePlayerNames(): SuggestionProvider<CommandSourceStack> =
        SuggestionProvider { context, builder ->
            SharedSuggestionProvider.suggest(context.source.server.playerNames.toList(), builder)
        }

    /**
     * Makes a species name safe to type without quotes.
     *
     * Brigadier's unquoted reader accepts only `[0-9A-Za-z_.+-]`, so a suggestion
     * of `Mr. Mime` or `Farfetch'd` would not parse if the player accepted it.
     * Dropping the offending characters is harmless because
     * [SpeciesAliases.normalize] strips them from both sides of every comparison
     * anyway.
     */
    private fun typeable(speciesName: String): String =
        speciesName.filter { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' || it == '+' }

    // ------------------------------------------------------------- utilities

    private const val PARTY_SLOTS = 6

    private fun service(): TradeExchangeService? = TradeExchange.service

    /**
     * Optional-argument readers.
     *
     * Brigadier throws `IllegalArgumentException` when an argument is not part of
     * the path that actually matched, which is how a positional-optional chain
     * reports "the player stopped typing here". Cobblemon's own commands read
     * optional arguments the same way.
     */
    private fun CommandContext<CommandSourceStack>.optionalString(name: String): String? =
        runCatching { StringArgumentType.getString(this, name) }.getOrNull()

    private fun CommandContext<CommandSourceStack>.optionalInt(name: String): Int? =
        runCatching { IntegerArgumentType.getInteger(this, name) }.getOrNull()

    private fun CommandContext<CommandSourceStack>.optionalBool(name: String): Boolean? =
        runCatching { BoolArgumentType.getBool(this, name) }.getOrNull()
}

/**
 * Thin wrapper that applies the server's `allowPcListings` setting so the
 * command layer never has to remember to pass it.
 */
private object PokemonLocatorFacade {
    fun party(player: ServerPlayer, slot: Int, service: TradeExchangeService): LocateResult =
        PokemonLocator.locateParty(player, slot, service.config.allowPcListings)

    fun pc(player: ServerPlayer, box: Int, slot: Int, service: TradeExchangeService): LocateResult =
        PokemonLocator.locatePc(player, box, slot, service.config.allowPcListings)

    fun reference(player: ServerPlayer, raw: String, service: TradeExchangeService): LocateResult =
        PokemonLocator.locate(player, raw, service.config.allowPcListings)

    fun all(player: ServerPlayer, service: TradeExchangeService): List<PokemonLocation> =
        PokemonLocator.listAll(player, service.config.allowPcListings)
}
