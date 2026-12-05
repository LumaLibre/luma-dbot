package dev.jsinco.luma.discord.moderation

import dev.jsinco.discord.framework.settings.AbstractOkaeriConfig
import eu.okaeri.configs.annotation.NameModifier
import eu.okaeri.configs.annotation.NameStrategy
import eu.okaeri.configs.annotation.Names

@Names(strategy = NameStrategy.HYPHEN_CASE, modifier = NameModifier.TO_LOWER_CASE)
class ModerationConfig : AbstractOkaeriConfig() {
    var mutedRoleId: String = "1334558508523192392"
}

@Names(strategy = NameStrategy.HYPHEN_CASE, modifier = NameModifier.TO_LOWER_CASE)
class PunishmentStore : AbstractOkaeriConfig() {
    var mutes: MutableMap<String, Long> = LinkedHashMap()

    var tempBans: MutableMap<String, Long> = LinkedHashMap()
}
