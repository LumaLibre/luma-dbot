package dev.jsinco.luma.discord.modules

import dev.jsinco.discord.framework.commands.DiscordCommand
import dev.jsinco.discord.framework.util.Module
import dev.jsinco.luma.discord.moderation.Moderation
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.hooks.SubscribeEvent
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.OptionData

@DiscordCommand(
    name = "unmute",
    description = "Unmute a member by removing the muted role",
    permission = Permission.MODERATE_MEMBERS,
    guildOnly = true
)
class UnmuteModule : Module {

    override fun getOptions(): List<OptionData> = listOf(
        OptionData(OptionType.USER, "user", "The member to unmute", true),
        OptionData(OptionType.STRING, "reason", "Why they're being unmuted", false)
    )

    override fun execute(event: SlashCommandInteractionEvent) {
        val guild = event.guild ?: return
        val moderator = event.member ?: return
        val target = event.getOption("user")?.asUser ?: return

        event.deferReply().queue()
        event.hook.sendMessage(
            Moderation.unmute(guild, moderator, target.id, event.getOption("reason")?.asString)
        ).queue()
    }

    @SubscribeEvent
    fun onMessageReceived(event: MessageReceivedEvent) {
        Moderation.handlePrefixRevokeCommand(event, "!unmute", Permission.MODERATE_MEMBERS, Moderation::unmute)
    }
}
