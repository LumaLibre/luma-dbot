package dev.jsinco.luma.discord.moderation

import dev.jsinco.discord.framework.logging.FrameWorkLogger
import dev.jsinco.discord.framework.scheduling.Tick
import dev.jsinco.discord.framework.scheduling.Tickable
import dev.jsinco.discord.framework.scheduling.TimeUnit

@Tick(unit = TimeUnit.SECONDS, delay = 15, period = 30)
class PunishmentExpiryTask : Tickable() {
    override fun onTick() {
        try {
            Moderation.processExpired()
        } catch (e: Exception) {
            FrameWorkLogger.error("Failed to process expired punishments", e)
        }
    }
}
