/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.ui

import com.tradeexchange.domain.Listing
import com.tradeexchange.domain.ListingSide
import com.tradeexchange.domain.PokemonSnapshot
import com.tradeexchange.domain.WantCriteria
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.Style

/**
 * Chat presentation.
 *
 * Everything a player sees is built here so the wording and colouring stay
 * consistent, and so the command layer can stay about behaviour. Vanilla
 * [Component] APIs are used throughout rather than Cobblemon's text helpers -
 * one less piece of another mod's internals to break on.
 */
object Texts {

    private val BRAND_COLOUR = ChatFormatting.AQUA
    private val MUTED = ChatFormatting.GRAY
    private val EMPHASIS = ChatFormatting.WHITE
    private val GOOD = ChatFormatting.GREEN
    private val BAD = ChatFormatting.RED
    private val SHINY = ChatFormatting.GOLD

    /** `[Trade Exchange] ` prefix carried by every message the mod sends. */
    fun prefix(): MutableComponent = Component.literal("[")
        .withStyle(MUTED)
        .append(Component.literal("Trade Exchange").withStyle(BRAND_COLOUR))
        .append(Component.literal("] ").withStyle(MUTED))

    fun info(body: Component): MutableComponent = prefix().append(body.copy().withStyle(EMPHASIS))

    fun info(body: String): MutableComponent = info(Component.literal(body))

    fun success(body: String): MutableComponent = prefix().append(Component.literal(body).withStyle(GOOD))

    fun failure(body: String): MutableComponent = prefix().append(Component.literal(body).withStyle(BAD))

    fun muted(body: String): MutableComponent = Component.literal(body).withStyle(MUTED)

    /**
     * A clickable `[ label ]` that runs [command].
     *
     * Uses RUN_COMMAND rather than SUGGEST_COMMAND so confirming a match really
     * is one click, which is the whole point of the match notification.
     */
    fun button(
        label: String,
        command: String,
        hover: String,
        colour: ChatFormatting = ChatFormatting.GREEN,
    ): MutableComponent = Component.literal("[$label]").withStyle(
        Style.EMPTY
            .withColor(colour)
            .withBold(true)
            .withClickEvent(ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
            .withHoverEvent(HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))),
    )

    /** The listing id, styled so it reads as a handle players can type. */
    fun listingId(id: String): MutableComponent =
        Component.literal("#$id").withStyle(ChatFormatting.YELLOW)

    /** One-line description of a want, e.g. `Gardevoir (shiny, Modest, IVs 25+)`. */
    fun describeWant(criteria: WantCriteria): MutableComponent {
        val line = Component.literal(criteria.speciesName).withStyle(EMPHASIS)
        val qualifiers = ArrayList<String>()
        when (criteria.requireShiny) {
            true -> qualifiers.add("shiny")
            false -> qualifiers.add("non-shiny")
            null -> Unit
        }
        criteria.natureName?.let { qualifiers.add(it) }
        criteria.minIvs?.let { qualifiers.add("IVs ${it}+") }
        criteria.offeringName?.let { qualifiers.add("offering ${it}") }

        if (qualifiers.isNotEmpty()) {
            line.append(muted(" (${qualifiers.joinToString(", ")})"))
        } else {
            line.append(muted(" (any)"))
        }
        return line
    }

    /** One-line description of an offered Pokemon, including its real IV spread. */
    fun describeHave(snapshot: PokemonSnapshot): MutableComponent {
        val line = Component.empty()
        if (snapshot.shiny) {
            line.append(Component.literal("✨ ").withStyle(SHINY)) // sparkles
        }
        line.append(Component.literal(snapshot.speciesName).withStyle(EMPHASIS))
        snapshot.nickname?.let { nickname ->
            line.append(muted(" \"$nickname\""))
        }

        val qualifiers = ArrayList<String>()
        qualifiers.add("Lv${snapshot.level}")
        snapshot.natureName?.let { qualifiers.add(it) }
        qualifiers.add("IVs ${snapshot.ivSpread()}")
        line.append(muted(" (${qualifiers.joinToString(", ")})"))
        return line
    }

    /** The `/pokewant list` row for one listing. */
    fun listingRow(listing: Listing, now: Long): MutableComponent {
        val row = Component.empty()
            .append(listingId(listing.id))
            .append(Component.literal(" "))
            .append(sideLabel(listing.side))
            .append(Component.literal(" "))

        when (listing.side) {
            ListingSide.WANT -> row.append(describeWant(listing.criteria!!))
            ListingSide.HAVE -> {
                row.append(describeHave(listing.offered!!))
                listing.seekingName?.let { row.append(muted(" for $it")) }
            }
        }

        row.append(muted(" - expires in ${formatDuration(listing.expiresAt - now)}"))
        row.append(Component.literal(" "))
        row.append(
            button(
                label = "cancel",
                command = "/pokewant cancel ${listing.id}",
                hover = "Remove listing #${listing.id}",
                colour = ChatFormatting.RED,
            ),
        )
        return row
    }

    fun sideLabel(side: ListingSide): MutableComponent = when (side) {
        ListingSide.WANT -> Component.literal("WANT").withStyle(ChatFormatting.LIGHT_PURPLE)
        ListingSide.HAVE -> Component.literal("HAVE").withStyle(ChatFormatting.BLUE)
    }

    /** Reputation badge shown beside a name in match notifications. */
    fun reputationBadge(completedTrades: Int): MutableComponent = when {
        completedTrades <= 0 -> Component.literal(" (no completed trades yet)").withStyle(MUTED)
        completedTrades == 1 -> Component.literal(" (1 completed trade)").withStyle(MUTED)
        else -> Component.literal(" ($completedTrades completed trades)").withStyle(MUTED)
    }

    /**
     * The one-time safety notice. Deliberately concrete about the two things
     * that actually defeat a bait-and-switch: finalise in the official GUI, and
     * read what is on the table rather than what was promised in chat.
     */
    fun antiScamReminder(): MutableComponent = prefix()
        .append(
            Component.literal(
                "Safety note: always finalise trades in Cobblemon's own trade screen, " +
                    "and check the Pokemon shown there matches what was promised. " +
                    "Nobody from this server needs your account details.",
            ).withStyle(ChatFormatting.YELLOW),
        )

    /** Renders a duration as `3d 4h`, `47h 12m`, `9m`, or `under a minute`. */
    fun formatDuration(millis: Long): String {
        if (millis <= 0) return "moments"
        val totalMinutes = millis / 60_000L
        if (totalMinutes < 1) return "under a minute"

        val days = totalMinutes / (60 * 24)
        val hours = (totalMinutes / 60) % 24
        val minutes = totalMinutes % 60

        return when {
            days > 0 -> if (hours > 0) "${days}d ${hours}h" else "${days}d"
            totalMinutes >= 60 -> if (minutes > 0) "${hours}h ${minutes}m" else "${hours}h"
            else -> "${minutes}m"
        }
    }
}
