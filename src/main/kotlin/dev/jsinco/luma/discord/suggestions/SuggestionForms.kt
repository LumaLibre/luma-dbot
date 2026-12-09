package dev.jsinco.luma.discord.suggestions

import dev.jsinco.luma.discord.Util
import dev.jsinco.luma.discord.commands.SuggestionResponseCommand.ResponseType
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.attachmentupload.AttachmentUpload
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.components.label.Label
import net.dv8tion.jda.api.components.selections.StringSelectMenu
import net.dv8tion.jda.api.components.textdisplay.TextDisplay
import net.dv8tion.jda.api.components.textinput.TextInput
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.interactions.FileType
import net.dv8tion.jda.api.modals.Modal
import net.dv8tion.jda.api.utils.FileUpload

internal enum class SuggestionCategory(val label: String, val color: Int) {
    //EVENT("Event (unreviewable)", 0xBD86FF),
    FUTURE_CONTENT("Custom Items/Event Content (unreviewable)", 0xF5A852),
    GENERAL("General (reviewable)", 0x40C9B1);

    val reviewable = true
}

internal object SuggestionForms {
    const val MAX_IMAGES = 10
    const val CREATE = "suggestion:create"
    const val START = "suggestion:start:"
    const val EDIT = "suggestion:edit"
    const val CLOSE = "suggestion:close"
    const val REOPEN = "suggestion:reopen"
    const val REVIEW = "suggestion:review"

    private fun title(value: String? = null): Label {
        val input = TextInput.create("title", TextInputStyle.SHORT)
            .setRequired(false).setMaxLength(100)
            .setPlaceholder("A short title")
        if (value != null) {
            input.setValue(value)
        }
        return Label.of("Title", input.build())
    }

    private fun text(value: String? = null): Label {
        val input = TextInput.create("text", TextInputStyle.PARAGRAPH)
            .setRequiredRange(-1, -1)
            .setPlaceholder("The body of your suggestion.")
        if (value != null) {
            input.setValue(value)
        }
        return Label.of("Your suggestion", input.build())
    }

    private fun images(label: String) = Label.of(label, AttachmentUpload.create("images")
        .setRequired(false).setRequiredRange(0, MAX_IMAGES).setFileTypes(listOf(FileType.IMAGE)).build())

    fun create(): Modal {
        val categories = StringSelectMenu.create("category").setRequired(true)
        SuggestionCategory.entries.forEach { categories.addOption(it.label, it.name) }
        return Modal.create(CREATE, "Suggest something for LumaMC")
            .addComponents(
                TextDisplay.of("Include as much detail as possible in your suggestion. Suggestions that lack depth or do not elaborate on the suggested feature will be closed. Custom item/event suggestions will not be reviewed."),
                Label.of("Category", categories.build()),
                title(),
                text(),
                images("Images")
            )
            .build()
    }

    fun edit(threadId: String, currentTitle: String?, current: String): Modal =
        Modal.create("$EDIT:$threadId", "Edit suggestion")
            .addComponents(title(currentTitle), text(current), images("Replace images"))
            .build()

    fun review(threadId: String): Modal {
        val outcomes = StringSelectMenu.create("outcome").setRequired(true)
        ResponseType.entries.forEach { outcomes.addOption(Util.formatEnumName(it.name), it.name) }
        val note = TextInput.create("note", TextInputStyle.PARAGRAPH)
            .setRequired(false).setMaxLength(1024).setPlaceholder("Add context for the author and the community.")
        return Modal.create("$REVIEW:$threadId", "Review suggestion")
            .addComponents(Label.of("Decision", outcomes.build()), Label.of("Review notes", note.build()))
            .build()
    }

    fun imageEmbeds(category: SuggestionCategory, images: List<FileUpload>) = images.map { image ->
        EmbedBuilder().setColor(category.color).setImage("attachment://${image.name}").build()
    }

    fun withThreadImages(embed: MessageEmbed, count: Int, url: String): MessageEmbed {
        val label = if (count == 1) {
            "View image"
        } else {
            "View **$count** images"
        }
        val builder = EmbedBuilder(embed).setImage(null)
        builder.fields.removeIf { it.name == "Attachments" }
        return builder.addField("Attachments", "[$label]($url)", false).build()
    }

    fun post(user: User, category: SuggestionCategory, title: String?, text: String) = EmbedBuilder()
        .setTitle(title)
        .setDescription(text)
        .setColor(category.color)
        .setThumbnail(user.effectiveAvatarUrl)
        .setFooter("By ${user.effectiveName}")
        .build()

    fun controls(category: SuggestionCategory, user: User) = EmbedBuilder()
        .setTitle("Suggestion by " + user.effectiveName)
        .setDescription("""
            Edit your suggestion or close this thread. There is no timeframe for suggestions to be reviewed and not all suggestions will be reviewed.
        """.trimIndent())
        .setColor(category.color)
        .build()

    fun reopenButton() = ActionRow.of(Button.success(REOPEN, "Reopen"))

    fun buttons(category: SuggestionCategory, reviewed: Boolean = false): ActionRow {
        val buttons = mutableListOf(Button.secondary(EDIT, "Edit"))
        if (!reviewed) {
            buttons.add(Button.danger(CLOSE, "Close"))
        }
        if (category.reviewable) {
            buttons.add(Button.primary(REVIEW, "Review"))
        }
        return ActionRow.of(buttons)
    }
}
