package dev.jsinco.luma.discord.suggestions

import dev.jsinco.discord.framework.logging.FrameWorkLogger
import dev.jsinco.luma.discord.Util
import dev.jsinco.luma.discord.commands.SuggestionResponseCommand.ResponseType
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import java.util.concurrent.ConcurrentHashMap

internal const val SUGGESTIONS_CHANNEL_ID = "1188329205973401621"
internal const val CLOSED = "Closed by author"
private val busy = ConcurrentHashMap.newKeySet<Long>()
private val ResponseType.reviewLabel get() = "Review: ${Util.formatEnumName(name)}"

internal fun SuggestionRecord.hasReview(embed: MessageEmbed) =
    reviewed || ResponseType.entries.any { embed.author?.name == it.reviewLabel }

internal fun SuggestionRecord.canReopen(embed: MessageEmbed, userId: String) =
    authorId == userId && embed.footer?.text == CLOSED && !hasReview(embed)

internal fun MessageEmbed.reviewedSuggestion(type: ResponseType): MessageEmbed =
    EmbedBuilder(this).setColor(Util.hexToIntColor(type.hex)).setAuthor(type.reviewLabel).build()

internal fun SuggestionCategory.threadName(title: String?, author: String) =
    title ?: "${label.substringBefore(" (")} • $author"

internal fun ThreadChannel.postSuggestionImages(
    category: SuggestionCategory,
    images: List<Message.Attachment>,
    imagesId: String? = null
): Message {
    val files = images.mapIndexed { index, image ->
        image.proxy.downloadAsFileUpload("suggestion-${index + 1}.${image.fileExtension?.lowercase()}")
    }
    val embeds = SuggestionForms.imageEmbeds(category, files)
    if (imagesId != null) {
        try {
            return editMessageEmbedsById(imagesId, embeds).setAttachments(files).complete()
        } catch (error: ErrorResponseException) {
            if (error.errorResponse != ErrorResponse.UNKNOWN_MESSAGE) {
                throw error
            }
            return postSuggestionImages(category, images)
        }
    }
    val message = sendMessageEmbeds(embeds).addFiles(files).complete()
    suggestionStore.update(id) { it.copy(imagesId = message.id) }
    return message
}

internal fun IReplyCallback.performSuggestionAction(
    publicConfirmation: Boolean = false,
    action: (InteractionHook) -> String?
) {
    deferReply(!publicConfirmation).queue { hook ->
        Thread.startVirtualThread {
            val result = try {
                action(hook)
            } catch (error: Exception) {
                error.printStackTrace()
                "Couldn’t finish that action. Check the suggestion and the bot’s channel permissions."
            }
            if (result == null) {
                return@startVirtualThread
            }
            if (publicConfirmation) {
                hook.deleteOriginal().flatMap { hook.sendMessage(result).setEphemeral(true) }.queue()
            } else {
                hook.editOriginal(result).queue()
            }
        }
    }
}

private fun IReplyCallback.withSuggestionLock(id: Long, action: () -> String) {
    performSuggestionAction {
        if (!busy.add(id)) {
            return@performSuggestionAction "This suggestion is being updated. Try again shortly."
        }
        try {
            action()
        } finally {
            busy.remove(id)
        }
    }
}

internal fun ButtonInteractionEvent.reopenSuggestion() {
    val thread = channel as? ThreadChannel
    if (thread == null || thread.parentChannel.id != SUGGESTIONS_CHANNEL_ID || message.author.idLong != jda.selfUser.idLong) {
        reply("Use the controls in the suggestion thread.").setEphemeral(true).queue()
        return
    }
    withSuggestionLock(thread.idLong) {
        val parent = thread.retrieveParentMessage().complete()
        val record = suggestionStore.find(parent)
        if (record?.authorId != user.id) {
            return@withSuggestionLock "Only the author can reopen this suggestion."
        }
        if (record.controlsId != messageId) {
            return@withSuggestionLock "These controls are outdated."
        }
        val embed = parent.embeds.firstOrNull()
        if (embed == null || !record.canReopen(embed, user.id)) {
            return@withSuggestionLock "Only suggestions closed by their author can be reopened."
        }
        if (thread.isLocked) {
            return@withSuggestionLock "This thread is locked by staff."
        }
        if (thread.isArchived) {
            thread.manager.setArchived(false).complete()
        }
        val reopened = EmbedBuilder(embed).setColor(record.category.color).setFooter("By ${user.effectiveName}").build()
        parent.editMessageEmbeds(reopened).complete()
        try {
            message.editMessageEmbeds(SuggestionForms.controls(record.category, user))
                .setComponents(SuggestionForms.buttons(record.category)).complete()
        } catch (error: Exception) {
            parent.editMessageEmbeds(embed).complete()
            throw error
        }
        "Suggestion reopened."
    }
}

internal fun IReplyCallback.withSuggestion(action: (ThreadChannel, Message) -> String) {
    val thread = channel as? ThreadChannel
    if (thread == null || thread.parentChannel.id != SUGGESTIONS_CHANNEL_ID) {
        reply("Use this in a LumaMC suggestion thread.").setEphemeral(true).queue()
        return
    }
    withSuggestionLock(thread.idLong) {
        val parent = thread.retrieveParentMessage().complete()
        if (thread.isLocked || parent.embeds.firstOrNull()?.footer?.text == CLOSED) {
            "This suggestion is closed."
        } else {
            action(thread, parent)
        }
    }
}

private fun responseEmbed(type: ResponseType, note: String?) = EmbedBuilder()
    .setTitle("Suggestion Response: ${Util.formatEnumName(type.name)}")
    .setDescription(type.definition)
    .setColor(Util.hexToIntColor(type.hex))
    .apply {
        if (!note.isNullOrBlank()) {
            addField("Review notes", note.trim(), false)
        }
    }
    .build()

internal fun reviewMessage(authorId: String, type: ResponseType, note: String?): MessageCreateData =
    MessageCreateBuilder().setEmbeds(responseEmbed(type, note))
        .setAllowedMentions(emptySet()).setContent("<@$authorId>").mentionUsers(authorId).build()

private fun ThreadChannel.updateReviewedControls(record: SuggestionRecord) {
    val controlsId = record.controlsId ?: return
    val controls = retrieveMessageById(controlsId).complete()
    val notice = EmbedBuilder(controls.embeds.first())
        .setDescription("This suggestion has been reviewed. The author can still edit it.").build()
    controls.editMessageEmbeds(notice).setComponents(SuggestionForms.buttons(record.category, reviewed = true)).complete()
}

internal fun respond(thread: ThreadChannel, parent: Message, type: ResponseType, note: String? = null): String {
    if (!parent.author.isBot) {
        thread.sendMessage(reviewMessage(parent.author.id, type, note)).complete()
        return "Review posted."
    }
    val record = suggestionStore.find(parent)
    val embed = parent.embeds.firstOrNull()
    if (record == null || embed == null) {
        return "This thread does not have a supported suggestion."
    }
    if (!record.category.reviewable) {
        return "This category is unreviewable."
    }
    thread.sendMessage(reviewMessage(record.authorId, type, note)).complete()
    suggestionStore.update(parent.id) { it.copy(reviewed = true) }
    try {
        thread.updateReviewedControls(record)
    } catch (error: Exception) {
        FrameWorkLogger.error("Could not update the controls for suggestion ${parent.id}", error)
    }
    try {
        parent.editMessageEmbeds(embed.reviewedSuggestion(type)).complete()
    } catch (error: Exception) {
        error.printStackTrace()
        return "Review posted, but I couldn’t update the original embed."
    }
    return "Review posted."
}
