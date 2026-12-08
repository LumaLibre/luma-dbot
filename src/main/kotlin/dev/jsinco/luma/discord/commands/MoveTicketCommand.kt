package dev.jsinco.luma.discord.commands

import dev.jsinco.discord.framework.Framework
import dev.jsinco.discord.framework.commands.CommandManager
import dev.jsinco.discord.framework.commands.CommandModule
import dev.jsinco.discord.framework.commands.DiscordCommand
import dev.jsinco.discord.framework.util.Module
import dev.jsinco.luma.discord.isHumanMessage
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.channel.concrete.Category
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.hooks.SubscribeEvent
import net.dv8tion.jda.api.interactions.commands.Command
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.OptionData

@DiscordCommand(
    name = "move",
    description = "Move this ticket to a different category.",
    guildOnly = true
)
class MoveTicketCommand : Module {

    companion object {
        private const val PREFIX_COMMAND = "!move"
        private const val TICKETS = "Tickets"
        private const val DEFAULT_KEY = "default"
        private val WHITESPACE = Regex("\\s+")
        private val INVALID_COMMAND_CHARS = Regex("[^\\p{L}\\p{N}_-]")
        private const val NO_PERMISSION = "You don't have permission to use this command."

        private val ALLOWED_ROLE_IDS = setOf("1188319828889587772", "1462161347868495895")

        fun canMove(member: Member?): Boolean =
            member != null && member.roles.any { it.id in ALLOWED_ROLE_IDS }

        val isTicketChannel = { channelName: String ->
            channelName.startsWith("ticket-")
        }

        val EPHEMERAL_OPTION = OptionData(OptionType.BOOLEAN, "ephemeral", "Only show the reply to you (default: false)")

        private fun categoryKey(categoryName: String): String? {
            val name = categoryName.trim()
            if (name.equals(TICKETS, ignoreCase = true)) {
                return DEFAULT_KEY
            }
            if (!name.startsWith("$TICKETS:", ignoreCase = true)) {
                return null
            }
            return name.substring(TICKETS.length + 1).trim().lowercase().ifEmpty { null }
        }

        fun ticketCategories(guild: Guild): Map<String, Category> {
            val result = linkedMapOf<String, Category>()
            guild.categories.forEach { category ->
                categoryKey(category.name)?.let { result.putIfAbsent(it, category) }
            }
            return result
        }

        fun findCategory(guild: Guild, name: String): Category? {
            val key = name.trim().lowercase()
            val categories = ticketCategories(guild)
            return categories[key]
                ?: categoryKey(name)?.let { categories[it] }
                ?: categories.entries.firstOrNull { aliasName(it.key) == key }?.value
        }

        private fun aliasName(key: String): String =
            key.replace(WHITESPACE, "-").replace(INVALID_COMMAND_CHARS, "").take(32)

        private fun availableList(guild: Guild): String =
            ticketCategories(guild).keys.joinToString(", ") { "`$it`" }.ifEmpty { "none" }

        private fun moveTicket(channel: TextChannel, name: String, onDone: (String) -> Unit) {
            if (!isTicketChannel(channel.name)) {
                return onDone("This command can only be used in a ticket channel.")
            }

            val category = findCategory(channel.guild, name) ?: return onDone(
                "Category `$name` not found. Available: ${availableList(channel.guild)}."
            )

            channel.manager.setParent(category).queue(
                { onDone("Ticket moved to `${category.name}`.") },
                { onDone("Couldn't move this ticket: ${it.message}") }
            )
        }

        fun moveTicket(event: SlashCommandInteractionEvent, name: String) {
            if (!canMove(event.member)) {
                event.reply(NO_PERMISSION).setEphemeral(true).queue()
                return
            }
            val channel = event.channel as? TextChannel ?: run {
                event.reply("This command can only be used in a ticket channel.").setEphemeral(true).queue()
                return
            }
            val ephemeral = event.getOption("ephemeral")?.asBoolean ?: false
            event.deferReply(ephemeral).queue()
            moveTicket(channel, name) { text -> event.hook.sendMessage(text).queue() }
        }
    }

    override fun register() {
        super.register()
        registerAliases()
    }

    private fun registerAliases() {
        val keys = Framework.getJda().guilds.flatMap { ticketCategories(it).keys }.distinct()
        keys.forEach { key ->
            val alias = aliasName(key)
            if (alias.isEmpty() || CommandManager.getCommand(alias) != null) {
                return@forEach
            }
            CommandManager.registerCommand(CategoryAliasCommand(alias, key))
        }
    }

    override fun getOptions(): List<OptionData> {
        return listOf(
            OptionData(OptionType.STRING, "cat", "The category to move this ticket to", true),
            EPHEMERAL_OPTION
        )
    }

    override fun execute(event: SlashCommandInteractionEvent) {
        moveTicket(event, event.getOption("cat")?.asString ?: return)
    }

    @SubscribeEvent
    fun onAutoComplete(event: CommandAutoCompleteInteractionEvent) {
        if (event.name != "move" || event.focusedOption.name != "cat") {
            return
        }
        val guild = event.guild ?: return event.replyChoices(emptyList()).queue()
        val typed = event.focusedOption.value.trim().lowercase()

        val choices = ticketCategories(guild).entries
            .filter { (key, category) -> typed.isEmpty() || key.contains(typed) || category.name.lowercase().contains(typed) }
            .sortedBy { (key, _) ->
                if (key.startsWith(typed)) {
                    0
                } else {
                    1
                }
            }
            .take(25)
            .map { (key, category) -> Command.Choice(category.name.take(100), key) }
        event.replyChoices(choices).queue()
    }

    @SubscribeEvent
    fun onMessageReceived(event: MessageReceivedEvent) {
        if (!event.isFromGuild || !event.message.isHumanMessage()) {
            return
        }
        val parts = event.message.contentRaw.trim().split(WHITESPACE, limit = 2)
        if (!parts[0].equals(PREFIX_COMMAND, ignoreCase = true)) {
            return
        }
        val member = event.member ?: return
        if (!canMove(member)) {
            return
        }

        val reply = { text: String -> event.message.reply(text).mentionRepliedUser(false).queue() }
        val channel = event.channel as? TextChannel ?: return reply("This command can only be used in a ticket channel.")
        val name = parts.getOrNull(1)?.trim()
        if (name.isNullOrEmpty()) {
            return reply("Usage: `$PREFIX_COMMAND <category>`. Available: ${availableList(event.guild)}.")
        }

        moveTicket(channel, name) { text -> reply(text) }
    }

    // Alias for /move cat:<category>, e.g. /handled. No no-args constructor, so registered by MoveTicketCommand.
    private class CategoryAliasCommand(alias: String, private val category: String) : CommandModule {
        private val info = DiscordCommand(
            name = alias,
            description = "Move this ticket to the ${category.replaceFirstChar { it.uppercase() }} category.".take(100),
            guildOnly = true
        )

        override fun getCommandInfo(): DiscordCommand = info

        override fun getOptions(): List<OptionData> = listOf(EPHEMERAL_OPTION)

        override fun execute(event: SlashCommandInteractionEvent) {
            moveTicket(event, category)
        }
    }
}
