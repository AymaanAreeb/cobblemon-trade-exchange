/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange

import com.cobblemon.mod.common.api.events.CobblemonEvents
import com.tradeexchange.command.TradeExchangeCommands
import com.tradeexchange.config.TradeExchangeConfig
import com.tradeexchange.integration.NatureIndex
import com.tradeexchange.integration.SpeciesIndex
import com.tradeexchange.notify.DiscordWebhook
import com.tradeexchange.service.TradeExchangeService
import com.tradeexchange.store.ExchangeStorage
import net.fabricmc.api.ModInitializer
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.world.level.storage.LevelResource
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Mod entrypoint.
 *
 * Trade Exchange is **server-side only**. Every player-facing surface - the
 * commands, the clickable chat, the on-screen title, the chime - is delivered
 * with vanilla packets from the server, and the trade itself is handed to
 * Cobblemon's own screen. Players connecting to a server that runs this mod
 * install nothing, which removes the usual "everyone update your mods folder"
 * barrier to a server actually adopting it.
 *
 * State lives on [service], which exists only while a server is running. The
 * mod is deliberately a no-op when no world is loaded, so every entry point
 * tolerates a null service rather than assuming one.
 */
object TradeExchange : ModInitializer {

    const val MOD_ID: String = "tradeexchange"

    @JvmStatic
    val LOGGER: Logger = LoggerFactory.getLogger("Cobblemon Trade Exchange")

    /** The live service, or `null` when no server is running. */
    @Volatile
    var service: TradeExchangeService? = null
        private set

    private var webhook: DiscordWebhook? = null

    override fun onInitialize() {
        registerCommands()
        registerLifecycle()
        registerCobblemonHooks()
        LOGGER.info("Cobblemon Trade Exchange loaded (server-side; clients need nothing).")
    }

    private fun registerCommands() {
        CommandRegistrationCallback.EVENT.register { dispatcher, _, _ ->
            TradeExchangeCommands.register(dispatcher)
        }
    }

    private fun registerLifecycle() {
        ServerLifecycleEvents.SERVER_STARTED.register { server ->
            // Species and natures come from datapacks, so the indexes are only
            // safe to build once the server has finished loading them.
            SpeciesIndex.invalidate()
            NatureIndex.invalidate()

            val configPath = FabricLoader.getInstance().configDir.resolve("$MOD_ID.json")
            val config = TradeExchangeConfig.load(configPath)

            // Per world save, so a book travels with a world backup and two
            // worlds on one instance never share listings.
            val dataDirectory = server.getWorldPath(LevelResource.ROOT).resolve(MOD_ID)

            val newWebhook = DiscordWebhook()
            webhook = newWebhook

            val newService = TradeExchangeService(
                server = server,
                configPath = configPath,
                storage = ExchangeStorage(dataDirectory),
                webhook = newWebhook,
                initialConfig = config,
            )
            newService.load()
            service = newService

            LOGGER.info(
                "Trade Exchange ready: listings expire after {}h, up to {} per player.",
                config.listingExpiryHours,
                config.maxActiveListingsPerPlayer,
            )
        }

        ServerLifecycleEvents.SERVER_STOPPING.register {
            service?.let { active ->
                runCatching { active.shutdown() }.onFailure {
                    LOGGER.error("Failed to save the trade book during shutdown", it)
                }
            }
            service = null
            webhook?.close()
            webhook = null
        }

        ServerTickEvents.END_SERVER_TICK.register { _ ->
            service?.tick()
        }

        ServerPlayConnectionEvents.JOIN.register { handler, _, _ ->
            service?.onPlayerJoin(handler.player)
        }

        // A datapack reload can add or remove species; drop the caches so the
        // next lookup rebuilds against what is actually registered.
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register { _, _, _ ->
            SpeciesIndex.invalidate()
            NatureIndex.invalidate()
        }
    }

    private fun registerCobblemonHooks() {
        // Listening to Cobblemon's own completion event, rather than assuming our
        // confirmation flow was followed, means the trade counter and listing
        // cleanup stay correct for trades arranged face to face as well.
        CobblemonEvents.TRADE_EVENT_POST.subscribe { event ->
            val active = service ?: return@subscribe
            runCatching { active.onTradeCompleted(event) }.onFailure {
                // Never let our bookkeeping break someone's completed trade.
                LOGGER.error("Failed to record a completed trade", it)
            }
        }
    }
}
