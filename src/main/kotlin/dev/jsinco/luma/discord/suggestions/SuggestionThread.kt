package dev.jsinco.luma.discord.suggestions

import dev.jsinco.discord.framework.logging.FrameWorkLogger
import dev.jsinco.luma.discord.Util
import dev.jsinco.luma.discord.commands.SuggestionResponseCommand.ResponseType
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import java.util.concurrent.ConcurrentHashMap

internal const val SUGGESTIONS_CHANNEL_ID = "1188329205973401621"
internal const val CLOSED = "Closed by author"
private val busy = ConcurrentHashMap.newKeySet<Long>()
private val profile = Regex("https://discord\\.com/users/(\\d{17,20})")
private val avatar = Regex("https://cdn\\.discordapp\\.com/avatars/(\\d{17,20})/.*")

internal fun MessageEmbed.suggestionAuthor(): String? {
    val id = author?.url?.let { profile.matchEntire(it)?.groupValues?.get(1) }
    if (id != null) {
        return id
    }
    if (!hasByline() && title?.startsWith("Suggestion from ") != true && categoryField() == null) {
        return null
    }
    return thumbnail?.url?.let { avatar.matchEntire(it)?.groupValues?.get(1) }
}

private fun MessageEmbed.categoryField() = fields.firstOrNull { it.name == "Category" }

private fun MessageEmbed.hasByline() = footer?.text?.startsWith("By ") == true || author?.name?.startsWith("By ") == true

private fun MessageEmbed.legacyCategory(): SuggestionCategory? {
    if (categoryField() != null || hasByline() || author?.name?.startsWith("Review: ") == true ||
        footer?.text?.startsWith("Review: ") == true) {
        return null
    }
    return SuggestionCategory.entries.find { it.label == title }
}

internal fun MessageEmbed.category(): SuggestionCategory? {
    val field = categoryField()
    if (field != null) {
        return SuggestionCategory.entries.find { it.label == field.value }
    }
    if (title != null && !hasByline()) {
        return legacyCategory()
    }
    return SuggestionCategory.entries.find { it.color == colorRaw }
}

internal fun MessageEmbed.suggestionTitle() = title?.takeUnless { legacyCategory() != null }

internal fun MessageEmbed.editedSuggestion(category: SuggestionCategory, title: String?, text: String) =
    EmbedBuilder(this).setTitle(title).setDescription(text).apply {
        if (legacyCategory() != null) {
            addField("Category", category.label, true)
        }
    }.build()

private val ResponseType.reviewLabel get() = "Review: ${Util.formatEnumName(name)}"

internal fun MessageEmbed.isReviewed() = ResponseType.entries.any {
    author?.name == it.reviewLabel || footer?.text == it.reviewLabel
}

internal fun SuggestionRecord.hasReview(embed: MessageEmbed) = reviewed || embed.isReviewed()

internal fun SuggestionRecord.canReopen(embed: MessageEmbed, userId: String) =
    authorId == userId && embed.footer?.text == CLOSED && !hasReview(embed)

internal fun MessageEmbed.reviewedSuggestion(type: ResponseType): MessageEmbed {
    val builder = EmbedBuilder(this).setColor(Util.hexToIntColor(type.hex)).setAuthor(type.reviewLabel)
    if (footer?.text?.startsWith("By ") != true) {
        val byline = author?.name?.takeUnless { it.startsWith("Review: ") }
        if (byline != null) {
            builder.setFooter(
                if (byline.startsWith("By ")) {
                    byline
                } else {
                    "By $byline"
                }
            )
        } else if (footer?.text?.startsWith("Review: ") == true) {
            builder.setFooter(null)
        }
    }
    return builder.build()
}

internal fun Message.moveReviewToAuthor() {
    if (channel.id != SUGGESTIONS_CHANNEL_ID || author.idLong != jda.selfUser.idLong) {
        return
    }
    val embed = embeds.singleOrNull() ?: return
    val status = embed.footer?.text ?: return
    val type = ResponseType.entries.find { it.reviewLabel == status } ?: return
    try {
        editMessageEmbeds(embed.reviewedSuggestion(type)).queue({}, {
            FrameWorkLogger.error("Could not move the review on suggestion $id", it)
        })
    } catch (error: Exception) {
        FrameWorkLogger.error("Could not move the review on suggestion $id", error)
    }
}

internal fun SuggestionCategory.threadName(title: String?, author: String) =
    title ?: "${label.substringBefore(" (")} • $author"

internal fun Message.removeThreadButton() {
    if (components.isEmpty() || channel.id != SUGGESTIONS_CHANNEL_ID || author.idLong != jda.selfUser.idLong) {
        return
    }
    val url = "https://discord.com/channels/${guild.id}/$id"
    val remaining = components.filterNot { row ->
        val button = (row as? ActionRow)?.components?.singleOrNull() as? Button
        button?.label == "Open thread" && button.url == url
    }
    if (remaining.size == components.size) {
        return
    }
    try {
        editMessageComponents(remaining).queue({}, {
            FrameWorkLogger.error("Could not remove the thread button from suggestion $id", it)
        })
    } catch (error: Exception) {
        FrameWorkLogger.error("Could not remove the thread button from suggestion $id", error)
    }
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

internal fun Message.withoutReopenButton() = components.filterNot { row ->
    val button = (row as? ActionRow)?.components?.singleOrNull() as? Button
    button?.customId == SuggestionForms.REOPEN
}

internal fun Message.moveReopenToControls() {
    val remaining = withoutReopenButton()
    if (remaining.size == components.size || !busy.add(idLong)) {
        return
    }
    try {
        val record = suggestionStore.find(this) ?: return
        val embed = embeds.firstOrNull() ?: return
        if (embed.footer?.text != CLOSED || record.hasReview(embed)) {
            return
        }
        val thread = jda.getThreadChannelById(id) ?: startedThread
            ?: channel.asTextChannel().retrieveArchivedPublicThreadChannels().firstOrNull { it.id == id }
            ?: return
        if (thread.parentChannel.id != SUGGESTIONS_CHANNEL_ID || thread.id != id) {
            return
        }
        val controls = record.controlsId?.let { thread.retrieveMessageById(it).complete() }
            ?: thread.getHistoryFromBeginning(10).complete().retrievedHistory.firstOrNull {
                it.author.idLong == jda.selfUser.idLong && it.embeds.firstOrNull()?.title == "Suggestion closed"
            } ?: return
        if (controls.author.idLong != jda.selfUser.idLong || controls.embeds.firstOrNull()?.title != "Suggestion closed") {
            return
        }
        val archived = thread.isArchived
        val locked = thread.isLocked
        if (archived || locked) {
            thread.manager.setArchived(false).setLocked(false).complete()
        }
        try {
            controls.editMessageComponents(SuggestionForms.reopenButton()).complete()
            suggestionStore.update(id) { it.copy(controlsId = controls.id) }
            editMessageComponents(remaining).complete()
        } catch (error: Exception) {
            if (locked) {
                thread.manager.setLocked(true).complete()
            }
            throw error
        } finally {
            if (archived) {
                thread.manager.setArchived(true).complete()
            }
        }
    } catch (error: Exception) {
        FrameWorkLogger.error("Could not move the Reopen button for suggestion $id", error)
    } finally {
        busy.remove(idLong)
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

internal fun reviewMessage(authorId: String?, type: ResponseType, note: String?): MessageCreateData {
    val message = MessageCreateBuilder().setEmbeds(responseEmbed(type, note)).setAllowedMentions(emptySet())
    if (authorId != null) {
        message.setContent("<@$authorId>").mentionUsers(authorId)
    }
    return message.build()
}

private fun ThreadChannel.updateReviewedControls(record: SuggestionRecord) {
    val controls = if (record.controlsId != null) {
        retrieveMessageById(record.controlsId).complete()
    } else {
        getHistoryFromBeginning(10).complete().retrievedHistory.firstOrNull { message ->
            message.author.idLong == jda.selfUser.idLong && message.components.any { row ->
                (row as? ActionRow)?.buttons?.any { it.customId == SuggestionForms.CLOSE } == true
            }
        } ?: return
    }
    val notice = EmbedBuilder(controls.embeds.first())
        .setDescription("This suggestion has been reviewed. The author can still edit it.").build()
    controls.editMessageEmbeds(notice).setComponents(SuggestionForms.buttons(record.category, reviewed = true)).complete()
}

internal fun respond(thread: ThreadChannel, parent: Message, type: ResponseType, note: String? = null): String {
    val embed = parent.embeds.firstOrNull()
    val fromBot = parent.author.idLong == thread.jda.selfUser.idLong
    val record = if (fromBot) {
        suggestionStore.find(parent)
    } else {
        null
    }
    val category = record?.category ?: if (fromBot) {
        embed?.category()
    } else {
        null
    }
    if (category != null && !category.reviewable) {
        return "This category is unreviewable."
    }
    val authorId = when {
        !parent.author.isBot -> parent.author.id
        !fromBot || embed == null -> return "This thread does not have a supported suggestion."
        record != null -> record.authorId
        category != null || embed.title?.startsWith("Suggestion from ") == true -> embed.suggestionAuthor()
        else -> return "This thread does not have a supported suggestion."
    }
    thread.sendMessage(reviewMessage(authorId, type, note)).complete()
    if (fromBot && embed != null) {
        if (record != null) {
            suggestionStore.update(parent.id) { it.copy(reviewed = true) }
            try {
                thread.updateReviewedControls(record)
            } catch (error: Exception) {
                FrameWorkLogger.error("Could not update the controls for suggestion ${parent.id}", error)
            }
        }
        val updated = embed.reviewedSuggestion(type)
        try {
            parent.editMessageEmbeds(updated).complete()
        } catch (error: Exception) {
            error.printStackTrace()
            return "Review posted, but I couldn’t update the original embed."
        }
    }
    return if (authorId == null) {
        "Review posted. This older suggestion has no identifiable author to notify."
    } else {
        "Review posted."
    }
}
