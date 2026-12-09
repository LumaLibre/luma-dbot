package dev.jsinco.luma.discord.modules

import dev.jsinco.discord.framework.commands.CommandModule
import dev.jsinco.discord.framework.commands.DiscordCommand
import dev.jsinco.discord.framework.util.Module
import dev.jsinco.luma.discord.commands.SuggestionResponseCommand.ResponseType
import dev.jsinco.luma.discord.suggestions.*
import dev.jsinco.luma.discord.isHumanMessage
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.MessageType
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.emoji.Emoji
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.events.message.MessageBulkDeleteEvent
import net.dv8tion.jda.api.events.message.MessageDeleteEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.events.session.SessionRecreateEvent
import net.dv8tion.jda.api.hooks.SubscribeEvent
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback
import net.dv8tion.jda.api.utils.messages.MessageEditBuilder
import java.util.concurrent.TimeUnit

@DiscordCommand(
    name = "suggestion",
    description = "Suggest something for LumaMC",
    permission = Permission.MESSAGE_SEND,
    guildOnly = true
)
class SuggestionsModule : Module {
    override fun persistRegistration() = true

    override fun execute(event: SlashCommandInteractionEvent) {
        if (event.guild?.getTextChannelById(SUGGESTIONS_CHANNEL_ID) == null) {
            return event.deny("Use this in LumaMC.")
        }
        event.replyModal(SuggestionForms.create()).queue()
    }

    @SubscribeEvent
    fun onMessageDelete(event: MessageDeleteEvent) {
        if (event.channel.id == SUGGESTIONS_CHANNEL_ID) {
            suggestionStore.remove(listOf(event.messageId))
        }
    }

    @SubscribeEvent
    fun onBulkDelete(event: MessageBulkDeleteEvent) {
        if (event.channel.id == SUGGESTIONS_CHANNEL_ID) {
            suggestionStore.remove(event.messageIds)
        }
    }

    @SubscribeEvent
    fun onSessionRecreate(event: SessionRecreateEvent) {
        suggestionStore.reconcile(event.jda)
    }

    @SubscribeEvent
    fun onMessageReceived(event: MessageReceivedEvent) {
        if (!event.isFromGuild) {
            return
        }
        if (event.message.type == MessageType.THREAD_CREATED && event.channel.id == SUGGESTIONS_CHANNEL_ID &&
            event.author.idLong == event.jda.selfUser.idLong) {
            event.message.delete().queue()
            return
        }
        if (!event.message.isHumanMessage() || !suggestionCommand.containsMatchIn(event.message.contentRaw)) {
            return
        }
        if (event.guild.getTextChannelById(SUGGESTIONS_CHANNEL_ID) == null) {
            return
        }
        val open = Button.primary(SuggestionForms.START + event.author.id, "Open suggestion form")
        event.message.reply("Write your suggestion here.")
            .mentionRepliedUser(false).setComponents(ActionRow.of(open)).queue { prompt ->
                prompt.delete().queueAfter(5, TimeUnit.MINUTES, {}, {})
            }
    }

    @SubscribeEvent
    fun onButton(event: ButtonInteractionEvent) {
        val id = event.componentId
        if (id.startsWith(SuggestionForms.START)) {
            if (id != SuggestionForms.START + event.user.id) {
                return event.deny("Use !suggestion to open your own form.")
            }
            event.replyModal(SuggestionForms.create()).queue()
            return
        }
        if (id == SuggestionForms.REOPEN) {
            event.reopenSuggestion()
            return
        }
        if (id !in setOf(SuggestionForms.EDIT, SuggestionForms.CLOSE, SuggestionForms.REVIEW)) {
            return
        }
        val thread = event.channel as? ThreadChannel
        if (thread == null || thread.parentChannel.id != SUGGESTIONS_CHANNEL_ID) {
            return event.deny("Invalid suggestion thread.")
        }
        if (id == SuggestionForms.CLOSE) {
            event.withSuggestion { channel, parent ->
                val embed = parent.embeds.firstOrNull()
                val record = suggestionStore.find(parent)
                if (embed == null || record?.authorId != event.user.id) {
                    return@withSuggestion "Only the author can close this suggestion."
                }
                if (record.controlsId != event.messageId) {
                    return@withSuggestion "These controls are outdated."
                }
                if (record.hasReview(embed)) {
                    return@withSuggestion "Reviewed suggestions cannot be closed."
                }
                if (!channel.guild.selfMember.hasPermission(channel, Permission.MANAGE_THREADS)) {
                    return@withSuggestion "I need Manage Threads to close this suggestion."
                }
                val closed = EmbedBuilder(embed).setColor(0x747F8D).setFooter(CLOSED).build()
                val notice = EmbedBuilder().setTitle("Suggestion closed").setDescription("The author ended this discussion.")
                    .setColor(0x747F8D).build()
                val controls = event.message
                val original = MessageEditBuilder.fromMessage(controls).build()
                parent.editMessageEmbeds(closed).complete()
                try {
                    controls.editMessageEmbeds(notice).setComponents(SuggestionForms.reopenButton()).complete()
                    channel.manager.setArchived(true).complete()
                } catch (error: Exception) {
                    parent.editMessageEmbeds(embed).complete()
                    controls.editMessage(original).queue()
                    throw error
                }
                "Suggestion closed."
            }
            return
        }
        thread.retrieveParentMessage().queue({ parent ->
            val embed = parent.embeds.firstOrNull()
            val record = suggestionStore.find(parent)
            when {
                embed == null || record == null ->
                    event.deny("This suggestion is unavailable.")
                thread.isLocked || embed.footer?.text == CLOSED -> event.deny("This suggestion is closed.")
                id == SuggestionForms.REVIEW -> {
                    if (!canReview(event.member, record.category)) {
                        event.deny("Only Staff and Devs can review General suggestions.")
                    } else {
                        event.replyModal(SuggestionForms.review(thread.id)).queue()
                    }
                }
                record.authorId != event.user.id -> event.deny("Only the author can edit this suggestion.")
                else -> event.replyModal(SuggestionForms.edit(thread.id, embed.title, embed.description.orEmpty())).queue()
            }
        }, { event.deny("Couldn’t load this suggestion.") })
    }

    @SubscribeEvent
    fun onModal(event: ModalInteractionEvent) {
        val channel = event.guild?.getTextChannelById(SUGGESTIONS_CHANNEL_ID) ?: return
        when (event.modalId) {
            SuggestionForms.CREATE -> event.performSuggestionAction(publicConfirmation = true) { hook ->
                val category = SuggestionCategory.entries.find { it.name == event.choice("category") }
                    ?: return@performSuggestionAction "Choose a category."
                val title = event.text("title")
                val text = event.text("text") ?: return@performSuggestionAction "Enter a suggestion."
                val images = event.images(channel.guild.maxFileSize) ?: return@performSuggestionAction IMAGE_ERROR
                val embed = SuggestionForms.post(event.user, category, title, text)
                val post = channel.sendMessageEmbeds(embed).complete()
                try {
                    if (suggestionStore.remember(post.id, SuggestionRecord(event.user.id, category)) == null) {
                        return@performSuggestionAction "This suggestion was deleted."
                    }
                } catch (error: Exception) {
                    error.printStackTrace()
                    post.delete().complete()
                    return@performSuggestionAction "Couldn’t save your suggestion. Please try again later."
                }
                val thread = try {
                    post.createThreadChannel(category.threadName(title, event.user.effectiveName)).complete()
                } catch (error: Exception) {
                    error.printStackTrace()
                    return@performSuggestionAction "Your [suggestion](${post.jumpUrl}) was posted, but I couldn’t create its thread. Please notify staff."
                }
                val link = "[Open thread](${thread.jumpUrl})"
                var imageError: String? = null
                if (images.isNotEmpty()) {
                    try {
                        val message = thread.postSuggestionImages(category, images)
                        post.editMessageEmbeds(SuggestionForms.withThreadImages(embed, images.size, message.jumpUrl)).complete()
                    } catch (error: Exception) {
                        error.printStackTrace()
                        imageError = "Your suggestion was posted, but I couldn’t finish attaching the images. Use Edit to retry. $link"
                    }
                }
                try {
                    val controls = thread.sendMessageEmbeds(SuggestionForms.controls(category, event.user))
                        .setComponents(SuggestionForms.buttons(category)).complete()
                    suggestionStore.update(post.id) { it.copy(controlsId = controls.id) }
                } catch (error: Exception) {
                    error.printStackTrace()
                    return@performSuggestionAction "Your suggestion was posted, but I couldn’t add the controls. $link"
                }
                post.addReaction(Emoji.fromUnicode("✅")).queue()
                post.addReaction(Emoji.fromUnicode("❌")).queue()
                try {
                    thread.addThreadMember(event.user).complete()
                    if (imageError != null) {
                        return@performSuggestionAction imageError
                    }
                    hook.editOriginal("Your suggestion has been posted! $link").queue()
                    null
                } catch (error: Exception) {
                    error.printStackTrace()
                    "Your suggestion was posted, but I couldn’t add you automatically. $link"
                }
            }
            "${SuggestionForms.EDIT}:${event.channel.id}" -> event.withSuggestion { thread, parent ->
                val embed = parent.embeds.firstOrNull()
                val record = suggestionStore.find(parent)
                if (embed == null || record?.authorId != event.user.id) {
                    return@withSuggestion "Only the author can edit this suggestion."
                }
                val category = record.category
                val title = event.text("title")
                val text = event.text("text") ?: return@withSuggestion "Enter a suggestion."
                val images = event.images(channel.guild.maxFileSize) ?: return@withSuggestion IMAGE_ERROR
                val edited = EmbedBuilder(embed).setTitle(title).setDescription(text).build()
                if (images.isEmpty()) {
                    parent.editMessageEmbeds(edited).complete()
                } else {
                    val message = thread.postSuggestionImages(category, images, record.imagesId)
                    val linked = SuggestionForms.withThreadImages(edited, images.size, message.jumpUrl)
                    parent.editMessageEmbeds(linked).setAttachments(emptyList()).complete()
                }
                if (title != embed.title) {
                    try {
                        thread.manager.setName(category.threadName(title, event.user.effectiveName)).complete()
                    } catch (error: Exception) {
                        error.printStackTrace()
                        return@withSuggestion "Suggestion updated, but I couldn’t rename the thread."
                    }
                }
                "Suggestion updated."
            }
            "${SuggestionForms.REVIEW}:${event.channel.id}" -> event.withSuggestion { thread, parent ->
                if (!canReview(event.member, suggestionStore.find(parent)?.category)) {
                    return@withSuggestion "Only Staff and Devs can review General suggestions."
                }
                val type = ResponseType.entries.find { it.name == event.choice("outcome") }
                    ?: return@withSuggestion "Choose a review decision."
                respond(thread, parent, type, event.getValue("note")?.asOptionalString)
            }
        }
    }

    private fun IReplyCallback.deny(message: String) = reply(message).setEphemeral(false).queue()

    private fun ModalInteractionEvent.choice(id: String) = getValue(id)?.asStringList?.singleOrNull()

    private fun ModalInteractionEvent.text(id: String) = getValue(id)?.asOptionalString?.trim()?.takeIf { it.isNotEmpty() }

    private fun ModalInteractionEvent.images(maxSize: Long) = getValue("images")?.asAttachmentList.orEmpty()
        .takeIf { files -> files.size <= SuggestionForms.MAX_IMAGES && files.all { it.isImage && !it.isVideo && it.size <= maxSize } }

    companion object {
        internal val suggestionCommand = Regex("""!suggest(?:ion)?(?![\p{L}\p{N}_])""", RegexOption.IGNORE_CASE)
        private const val IMAGE_ERROR = "Upload up to ${SuggestionForms.MAX_IMAGES} images within the server’s file size limit."
        private val reviewerRoles = setOf("1188319828889587772", "1462161347868495895")
        private fun canReview(member: Member?, category: SuggestionCategory?) =
            canReview(member?.roles.orEmpty().map { it.id }, category)

        internal fun canReview(roles: List<String>, category: SuggestionCategory?) =
            category?.reviewable == true && roles.any { it in reviewerRoles }
    }
}

@DiscordCommand(name = "suggest", description = "Suggest something for LumaMC", guildOnly = true)
class SuggestAlias : CommandModule {
    override fun execute(event: SlashCommandInteractionEvent) = SuggestionsModule().execute(event)
}
