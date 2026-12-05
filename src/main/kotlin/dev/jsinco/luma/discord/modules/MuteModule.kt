package dev.jsinco.luma.discord.modules

import dev.jsinco.discord.framework.commands.DiscordCommand
import dev.jsinco.discord.framework.util.Module
import dev.jsinco.luma.discord.moderation.Moderation
import dev.jsinco.luma.discord.moderation.PunishmentLength
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.events.guild.member.GuildMemberJoinEvent
import net.dv8tion.jda.api.events.guild.member.GuildMemberRoleRemoveEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.hooks.SubscribeEvent
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.OptionData

@DiscordCommand(
    name = "mute",
    description = "Mute a member by giving them the muted role",
    permission = Permission.MODERATE_MEMBERS,
    guildOnly = true
)
class MuteModule : Module {

    override fun getOptions(): List<OptionData> = listOf(
        OptionData(OptionType.USER, "user", "The member to mute", true),
        OptionData(OptionType.STRING, "time", "How long, e.g. 30m, 2h, 7d, 1w or perm", true),
        OptionData(OptionType.STRING, "reason", "Why they're being muted", false)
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
            Moderation.mute(guild, moderator, target.id, length, event.getOption("reason")?.asString)
        ).queue()
    }

    @SubscribeEvent
    fun onMessageReceived(event: MessageReceivedEvent) {
        Moderation.handlePrefixCommand(event, "!mute", Permission.MODERATE_MEMBERS, Moderation::mute)
    }

    @SubscribeEvent
    fun onMemberJoin(event: GuildMemberJoinEvent) {
        Moderation.onMemberJoin(event.member)
    }

    @SubscribeEvent
    fun onRoleRemove(event: GuildMemberRoleRemoveEvent) {
        Moderation.onRoleRemoved(event.member, event.roles)
    }
}
