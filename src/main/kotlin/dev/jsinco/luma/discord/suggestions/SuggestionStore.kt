package dev.jsinco.luma.discord.suggestions

import com.google.common.cache.CacheBuilder
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dev.jsinco.discord.framework.Framework
import dev.jsinco.discord.framework.logging.FrameWorkLogger
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class SuggestionRecord(
    val authorId: String,
    val category: SuggestionCategory,
    val reviewed: Boolean = false,
    val controlsId: String? = null
)

internal val suggestionStore by lazy { SuggestionStore(Framework.getDataFolderPath().resolve("suggestions.json")) }

internal class SuggestionStore(private val file: Path) {
    private val gson = Gson()
    private val type = object : TypeToken<Map<String, SuggestionRecord>>() {}.type
    private val checking = AtomicBoolean()
    private val deleted = CacheBuilder.newBuilder().maximumSize(4096).expireAfterWrite(5, TimeUnit.MINUTES)
        .build<String, Boolean>()
    private var records: Map<String, SuggestionRecord> = if (Files.notExists(file)) {
        emptyMap()
    } else {
        val loaded = requireNotNull(gson.fromJson<Map<String, SuggestionRecord>>(Files.readString(file), type))
        loaded.forEach { (id, record) ->
            require(id.toLongOrNull() != null && record.authorId.toLongOrNull() != null)
            requireNotNull(record.category)
        }
        loaded
    }

    private fun save(next: Map<String, SuggestionRecord>) {
        Files.createDirectories(file.parent)
        val temp = Files.createTempFile(file.parent, "suggestions-", ".tmp")
        try {
            Files.writeString(temp, gson.toJson(next, type))
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
            records = next
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    @Synchronized
    fun remember(id: String, record: SuggestionRecord): SuggestionRecord? {
        if (deleted.getIfPresent(id) != null) {
            return null
        }
        records[id]?.let { return it }
        save(records + (id to record))
        return record
    }

    @Synchronized
    fun find(parent: Message): SuggestionRecord? {
        if (parent.channel.id != SUGGESTIONS_CHANNEL_ID || parent.author.idLong != parent.jda.selfUser.idLong) {
            return null
        }
        records[parent.id]?.let { return it }
        val embed = parent.embeds.firstOrNull() ?: return null
        val author = embed.suggestionAuthor() ?: return null
        val category = embed.category() ?: return null
        return remember(parent.id, SuggestionRecord(author, category))
    }

    @Synchronized
    fun update(id: String, transform: (SuggestionRecord) -> SuggestionRecord) {
        val record = records[id] ?: return
        val updated = transform(record)
        if (updated != record) {
            save(records + (id to updated))
        }
    }

    @Synchronized
    fun remove(ids: Collection<String>) {
        ids.forEach { deleted.put(it, true) }
        if (ids.any { it in records }) {
            save(records - ids.toSet())
        }
    }

    fun checkMessages(retrieve: (String) -> Unit) {
        val ids = synchronized(this) { records.keys.toList() }
        val missing = mutableListOf<String>()
        try {
            for (id in ids) {
                try {
                    retrieve(id)
                } catch (error: ErrorResponseException) {
                    if (error.errorResponse != ErrorResponse.UNKNOWN_MESSAGE) {
                        throw error
                    }
                    missing.add(id)
                }
            }
        } finally {
            if (missing.isNotEmpty()) {
                remove(missing)
            }
        }
    }

    fun reconcile(jda: JDA) {
        val channel = jda.getTextChannelById(SUGGESTIONS_CHANNEL_ID) ?: return
        if (!checking.compareAndSet(false, true)) {
            return
        }
        Thread.startVirtualThread {
            try {
                checkMessages { id ->
                    val post = channel.retrieveMessageById(id).complete()
                    val embed = post.embeds.firstOrNull()
                    if (embed?.isReviewed() == true) {
                        update(id) { it.copy(reviewed = true) }
                    }
                    if (embed?.footer?.text == CLOSED) {
                        post.moveReopenToControls()
                    } else {
                        post.removeThreadButton()
                    }
                    post.moveReviewToAuthor()
                }
            } catch (error: Exception) {
                FrameWorkLogger.error("Could not finish checking for deleted suggestions", error)
            } finally {
                checking.set(false)
            }
        }
    }
}
