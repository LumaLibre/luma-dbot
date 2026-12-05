package dev.jsinco.luma.discord.modules

import dev.jsinco.discord.framework.commands.DiscordCommand
import dev.jsinco.discord.framework.util.Module
import dev.jsinco.luma.discord.moderation.Moderation
import dev.jsinco.luma.discord.moderation.PunishmentLength
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.events.guild.GuildUnbanEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.hooks.SubscribeEvent
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.OptionData

@DiscordCommand(
    name = "ban",
    description = "Ban a user, optionally for a limited time",
    permission = Permission.BAN_MEMBERS,
    guildOnly = true
)
class BanModule : Module {

    override fun getOptions(): List<OptionData> = listOf(
        OptionData(OptionType.USER, "user", "The user to ban", true),
        OptionData(OptionType.STRING, "time", "How long, e.g. 30m, 2h, 7d, 1w or perm", true),
        OptionData(OptionType.STRING, "reason", "Why they're being banned", false)
    )

    override fun execute(event: SlashCommandInteractionEvent) {
        val guild = event.guild ?: return
        val moderator = event.member ?: return
        val target = event.getOption("user")?.asUser ?: return
        val time = event.getOption("time")?.asString ?: return
        val length = PunishmentLength.parse(time) ?: run {
            event.reply("`$time` isn't a valid time. Use ${PunishmentLength.USAGE_HINT}.").setEphemeral(true).queue()
            return
        }

        event.deferReply().queue()
        event.hook.sendMessage(
            Moderation.ban(guild, moderator, target.id, length, event.getOption("reason")?.asString)
        ).queue()
    }

    @SubscribeEvent
    fun onMessageReceived(event: MessageReceivedEvent) {
        Moderation.handlePrefixCommand(event, "!ban", Permission.BAN_MEMBERS, Moderation::ban)
    }

    @SubscribeEvent
    fun onUnban(event: GuildUnbanEvent) {
        Moderation.onUnban(event.guild, event.user.id)
    }
}
