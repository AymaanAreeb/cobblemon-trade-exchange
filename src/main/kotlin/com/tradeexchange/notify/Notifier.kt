/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package com.tradeexchange.notify

import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import java.util.UUID

/**
 * In-game notification delivery.
 *
 * Everything here is driven from the server with vanilla packets, which is why
 * this mod is server-side only: the on-screen title, the chime and the clickable
 * chat message all work on an unmodified client. Players joining a server that
 * runs Trade Exchange install nothing.
 */
object Notifier {

    fun chat(player: ServerPlayer, message: Component) {
        player.sendSystemMessage(message)
    }

    /** Resolves an online player by stored UUID string, or `null` if offline. */
    fun online(server: MinecraftServer, playerUuid: String): ServerPlayer? {
        val uuid = runCatching { UUID.fromString(playerUuid) }.getOrNull() ?: return null
        return server.playerList.getPlayer(uuid)
    }

    /**
     * Shows a title/subtitle pair. Timings are in ticks; the defaults are a
     * quick fade with a two-second hold, long enough to read a species name
     * without covering the screen during a fight.
     */
    fun title(
        player: ServerPlayer,
        title: Component,
        subtitle: Component,
        fadeInTicks: Int = 5,
        stayTicks: Int = 40,
        fadeOutTicks: Int = 10,
    ) {
        player.connection.send(ClientboundSetTitlesAnimationPacket(fadeInTicks, stayTicks, fadeOutTicks))
        player.connection.send(ClientboundSetSubtitleTextPacket(subtitle))
        player.connection.send(ClientboundSetTitleTextPacket(title))
    }

    /** A short chime, so a match is noticed even when chat is busy. */
    fun chime(player: ServerPlayer) {
        player.playNotifySound(SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 0.7f, 1.2f)
    }
}
