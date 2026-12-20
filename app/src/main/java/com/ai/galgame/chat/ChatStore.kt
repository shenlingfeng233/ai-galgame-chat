package com.ai.galgame.chat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

internal val libraryJson = Gson()

class ChatStore(private val context: Context) {
    private data class Archive(val library: Library, val attachmentSet: String)

    private val lock = Any()
    private val database = AtomicFile(File(context.filesDir, "library-v1.json"))
    private val attachments = File(context.filesDir, "attachments").apply { mkdirs() }
    private val archive = try {
        database.openRead().bufferedReader(Charsets.UTF_8).use {
            libraryJson.fromJson(it, Archive::class.java) ?: error("本地数据为空。")
        }
    } catch (_: java.io.FileNotFoundException) {
        Archive(Library(), newId())
    }
    private var activeSet = File(attachments, UUID.fromString(archive.attachmentSet).toString()).apply { mkdirs() }
    private val mutable = MutableStateFlow(archive.library.recoverInterrupted())
    private val pinnedSets = mutableMapOf<File, Int>()
    private val pendingCleanup = mutableSetOf<String>()
    val state = mutable.asStateFlow()

    private fun Library.recoverInterrupted() = copy(conversations = conversations.map { conversation ->
        conversation.copy(messages = conversation.messages.map { message ->
            when {
                message.state == MessageState.GENERATING -> message.copy(
                    state = MessageState.STOPPED, error = "上次生成已中断。"
                )
                message.optionState == OptionState.GENERATING -> message.copy(optionState = OptionState.STOPPED)
                else -> message
            }
        })
    })

    private fun persist(library: Library, set: File) {
        val output = database.startWrite()
        try {
            val writer = output.bufferedWriter(Charsets.UTF_8)
            libraryJson.toJson(Archive(library, set.name), writer)
            writer.flush()
            database.finishWrite(output)
        } catch (failure: Exception) {
            database.failWrite(output)
            throw failure
        }
    }

    private fun update(persist: Boolean = true, transform: (Library) -> Library) = synchronized(lock) {
        val next = transform(mutable.value)
        if (persist) persist(next, activeSet)
        mutable.value = next
    }

    fun updateSettings(transform: (Settings) -> Settings) = update { it.copy(settings = transform(it.settings)) }

    fun putCharacter(character: Character) = update { it.copy(characters = it.characters.upsert(character.copy(updated = now())) { row -> row.id }) }

    fun deleteCharacter(id: String) = synchronized(lock) {
        val removed = mutable.value.conversations.filter { it.characterId == id }
        update { library ->
            library.copy(characters = library.characters.filterNot { it.id == id },
                conversations = library.conversations.filterNot { it.characterId == id },
                memories = library.memories.filterNot { it.characterId == id })
        }
        removeUnusedAttachments(removed)
    }

    fun createConversation(characterId: String): String {
        val conversation = Conversation(characterId = characterId, title = "新会话")
        update { library ->
            require(library.characters.any { it.id == characterId }) { "该角色已删除。" }
            library.copy(conversations = library.conversations + conversation)
        }
        return conversation.id
    }

    fun updateConversation(id: String, transform: (Conversation) -> Conversation) =
        changeConversation(id, transform = transform)

    internal fun changeConversation(id: String, persist: Boolean = true, transform: (Conversation) -> Conversation) = update(persist) {
        it.copy(conversations = it.conversations.map { row -> if (row.id == id) transform(row).copy(updated = now()) else row })
    }

    fun branch(conversationId: String, messageId: String): String = fork(conversationId, messageId, "剧情分支") { it }

    internal fun fork(conversationId: String, messageId: String, label: String, transform: (List<Message>) -> List<Message>): String {
        val id = newId()
        update { library ->
            val origin = library.conversations.firstOrNull { it.id == conversationId } ?: error("会话已删除。")
            val index = origin.messages.indexOfFirst { it.id == messageId }
            require(index >= 0) { "找不到分支起点。" }
            val prefix = origin.messages.take(index + 1).map { message ->
                message.copy(id = newId(),
                    state = if (message.state == MessageState.GENERATING) MessageState.STOPPED else message.state,
                    optionState = if (message.optionState == OptionState.GENERATING) OptionState.STOPPED else message.optionState)
            }
            val branch = Conversation(id = id, characterId = origin.characterId,
                title = "${origin.title.take(32)} · $label", messages = transform(prefix),
                sourceId = origin.id, branchMessageId = messageId,
                providerId = origin.providerId, optionsProviderId = origin.optionsProviderId)
            library.copy(conversations = library.conversations + branch)
        }
        return id
    }

    fun deleteConversation(id: String) = synchronized(lock) {
        val removed = mutable.value.conversations.filter { it.id == id }
        update { library ->
            library.copy(conversations = library.conversations.filterNot { it.id == id }.map {
                if (it.sourceId == id) it.copy(sourceId = null, branchMessageId = null) else it
            })
        }
        removeUnusedAttachments(removed)
    }

    fun putMemory(memory: CharacterMemory) = update {
        if (it.characters.none { row -> row.id == memory.characterId }) it
        else it.copy(memories = it.memories.upsert(memory.copy(updated = now())) { row -> row.id })
    }

    fun deleteMemory(id: String) = update { it.copy(memories = it.memories.filterNot { row -> row.id == id }) }

    fun putProvider(provider: Provider) = update {
        it.copy(providers = it.providers.upsert(provider) { row -> row.id },
            settings = if (it.settings.defaultProviderId == null) it.settings.copy(defaultProviderId = provider.id) else it.settings)
    }

    fun deleteProvider(id: String) = update { library ->
        val providers = library.providers.filterNot { it.id == id }
        library.copy(providers = providers, conversations = library.conversations.map {
            it.copy(providerId = it.providerId?.takeUnless { value -> value == id },
                optionsProviderId = it.optionsProviderId?.takeUnless { value -> value == id })
        }, settings = library.settings.copy(
            defaultProviderId = if (library.settings.defaultProviderId == id) providers.firstOrNull()?.id else library.settings.defaultProviderId,
            optionsProviderId = library.settings.optionsProviderId?.takeUnless { it == id }))
    }

    fun putSearch(config: SearchConfig) = update {
        it.copy(searches = it.searches.upsert(config) { row -> row.service.name },
            settings = if (it.settings.preferredSearch == null) it.settings.copy(preferredSearch = config.service) else it.settings)
    }

    fun deleteSearch(service: SearchService) = update { library ->
        library.copy(searches = library.searches.filterNot { it.service == service },
            settings = library.settings.copy(preferredSearch = library.settings.preferredSearch?.takeUnless { it == service }))
    }

    fun importAttachment(uri: Uri): Attachment {
        val resolver = context.contentResolver
        require(uri.scheme == "content") { "请选择系统文件选择器中的文件。" }
        val metadata = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) (it.getString(0) ?: "附件") to (if (it.isNull(1)) -1 else it.getLong(1))
            else "附件" to -1L
        }
        require((metadata?.second ?: -1) <= MAX_ATTACHMENT_BYTES) { "单个附件不得超过 20 MB。" }
        val name = metadata?.first?.substringAfterLast('/')?.substringAfterLast('\\')?.takeLast(180).orEmpty().ifBlank { "附件" }
        val mime = resolver.getType(uri)?.substringBefore(';')?.lowercase() ?: "application/octet-stream"
        val id = newId()
        val target = File.createTempFile("attachment-", ".tmp", context.cacheDir)
        var count = 0L
        try {
            val source = resolver.openInputStream(uri) ?: error("无法打开附件。")
            source.use { input -> target.outputStream().buffered().use { output ->
                val buffer = ByteArray(16384)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    count += read
                    require(count <= MAX_ATTACHMENT_BYTES) { "单个附件不得超过 20 MB。" }
                    output.write(buffer, 0, read)
                }
            } }
            require(count > 0) { "附件是空文件。" }
            synchronized(lock) {
                val destination = File(activeSet, id)
                check(target.renameTo(destination)) { "无法保存附件。" }
            }
            return Attachment(id, name, mime.take(200), count)
        } finally {
            target.delete()
        }
    }

    fun attachmentBytes(attachment: Attachment): ByteArray = synchronized(lock) {
        val file = File(activeSet, UUID.fromString(attachment.id).toString())
        require(attachment.size in 1..MAX_ATTACHMENT_BYTES && file.isFile && file.length() == attachment.size) {
            "附件「${attachment.name}」不存在或已损坏。"
        }
        file.readBytes()
    }

    fun <T> withSnapshot(action: (Library, File) -> T): T {
        val (library, folder) = synchronized(lock) {
            pinnedSets[activeSet] = (pinnedSets[activeSet] ?: 0) + 1
            mutable.value to activeSet
        }
        try {
            return action(library, folder)
        } finally {
            synchronized(lock) {
                val remaining = pinnedSets.getValue(folder) - 1
                if (remaining > 0) pinnedSets[folder] = remaining else {
                    pinnedSets.remove(folder)
                    if (folder != activeSet) folder.deleteRecursively() else cleanAttachments()
                }
            }
        }
    }

    private fun removeUnusedAttachments(conversations: List<Conversation>) {
        pendingCleanup += conversations.asSequence().flatMap { it.messages.asSequence() }
            .flatMap { it.attachments.asSequence() }.map { it.id }.toSet()
        if (activeSet !in pinnedSets) cleanAttachments()
    }

    private fun cleanAttachments() {
        if (pendingCleanup.isEmpty()) return
        val kept = mutable.value.conversations.asSequence().flatMap { it.messages.asSequence() }
            .flatMap { it.attachments.asSequence() }.map { it.id }.toSet()
        for (id in pendingCleanup - kept) File(activeSet, id).delete()
        pendingCleanup.clear()
    }

    fun createAttachmentSet(): File = File(attachments, newId()).also { check(it.mkdir()) { "无法创建附件目录。" } }

    fun replaceFromBackup(library: Library, attachmentSet: File) {
        synchronized(lock) {
            check(attachmentSet.parentFile == attachments && attachmentSet.isDirectory && attachmentSet != activeSet)
            val prepared = library.recoverInterrupted()
            persist(prepared, attachmentSet)
            val previous = activeSet
            activeSet = attachmentSet
            pendingCleanup.clear()
            mutable.value = prepared
            if (previous !in pinnedSets) previous.deleteRecursively()
        }
    }

    companion object {
        const val MAX_ATTACHMENT_BYTES = 20L * 1024 * 1024
    }
}

private fun <T> List<T>.upsert(row: T, key: (T) -> String): List<T> =
    if (any { key(it) == key(row) }) map { if (key(it) == key(row)) row else it } else this + row
