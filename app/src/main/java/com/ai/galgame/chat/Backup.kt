package com.ai.galgame.chat

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Reader
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object Backup {
    private const val FORMAT = "com.ai.galgame.chat.backup"
    private const val VERSION = 1
    private const val LIBRARY = "library.json"
    private const val MANIFEST = "manifest.json"
    private const val ATTACHMENTS = "attachments/"
    private const val MIB = 1024L * 1024
    private const val MAX_ATTACHMENT = ChatStore.MAX_ATTACHMENT_BYTES
    private const val MAX_ATTACHMENTS = 2048
    private const val MAX_ATTACHMENT_BYTES = 512 * MIB
    private const val MAX_LIBRARY = 16 * MIB
    private const val MAX_MANIFEST = MIB
    private const val MAX_ARCHIVE = 544 * MIB
    private const val MAX_JSON_NODES = 500_000
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val sha256 = Regex("[0-9a-f]{64}")
    private val clockTime = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
    private val secretNames = setOf(
        "key", "token", "secret", "password", "passwd", "passphrase", "credential", "credentials", "auth",
        "authorization", "proxyauthorization", "cookie", "setcookie", "bearer", "signature", "sig",
        "privatekey", "accesskey", "clientkey", "xauthtoken", "xaccesskey", "accesskeyid", "xamzsecuritytoken",
        "xamzcredential", "xgoogcredential", "xamzsignature", "xgoogsignature", "xapikey", "xgoogapikey",
        "apitoken", "accesstoken", "refreshtoken", "authtoken", "bearertoken", "sessiontoken", "idtoken", "oauthtoken",
    )
    private val gson = libraryJson

    fun export(context: Context, uri: Uri, store: ChatStore) {
        safUri(uri)
        store.withSnapshot { original, folder ->
            val library = portable(original)
            val attachments = validate(library)
            attachments.values.forEach { attachment ->
                val file = File(folder, attachment.id)
                verify(file.isFile && file.length() == attachment.size, "Missing or invalid attachment")
            }
            val destination = context.contentResolver.openOutputStream(uri, "wt")
                ?: throw IOException("Cannot open backup destination")
            ZipOutputStream(destination.buffered()).use { zip ->
                val files = linkedMapOf(LIBRARY to writeEntry(zip, LIBRARY, MAX_LIBRARY) { output ->
                    val writer = OutputStreamWriter(output, Charsets.UTF_8)
                    gson.toJson(library, writer)
                    writer.flush()
                })
                for ((id, attachment) in attachments) {
                    val name = ATTACHMENTS + id
                    files[name] = writeEntry(zip, name, attachment.size) { output ->
                        File(folder, id).inputStream().use { transfer(it, output, attachment.size) }
                    }
                    verify(files.getValue(name).size == attachment.size, "Attachment changed during export")
                }
                writeEntry(zip, MANIFEST, MAX_MANIFEST) { output ->
                    val entries = JsonObject()
                    for ((name, file) in files) entries.add(name, JsonObject().apply {
                        addProperty("size", file.size)
                        addProperty("sha256", file.digest)
                    })
                    writeJson(JsonObject().apply {
                        addProperty("format", FORMAT)
                        addProperty("version", VERSION)
                        add("entries", entries)
                    }, output)
                }
            }
        }
    }

    fun restore(context: Context, uri: Uri, store: ChatStore) {
        safUri(uri)
        val archive = File.createTempFile("chat-backup-", ".zip", context.cacheDir)
        var staged: File? = null
        var committed = false
        try {
            val source = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Cannot open backup document")
            source.use { input -> archive.outputStream().buffered().use { transfer(input, it, MAX_ARCHIVE) } }

            // The central directory catches truncated ZIPs. Reading local entries also catches
            // name mismatches and hidden or duplicate local entries.
            val (files, manifest) = readDirectory(archive)
            val library = ZipInputStream(archive.inputStream().buffered()).use { zip ->
                val libraryEntry = zip.nextEntry ?: throw IOException("Missing library entry")
                verify(libraryEntry.name == LIBRARY, "Library entry must be first")
                val libraryFile = files.getValue(LIBRARY)
                val library = portable(readLibrary(readEntryJson(zip, libraryFile.fingerprint)))
                libraryFile.checkMetadata(libraryEntry)
                val attachments = validate(library)
                verify(files.keys == attachments.keys.mapTo(mutableSetOf(LIBRARY)) { ATTACHMENTS + it },
                    "Backup attachment entries do not match the library")
                attachments.forEach { (id, attachment) ->
                    verify(files.getValue(ATTACHMENTS + id).fingerprint.size == attachment.size, "Attachment size mismatch")
                }

                val folder = store.createAttachmentSet().also { staged = it }
                val seen = mutableSetOf(LIBRARY)
                while (true) {
                    val entry = zip.nextEntry ?: throw IOException("Missing backup manifest")
                    val name = entry.name
                    verify(seen.add(name), "Duplicate ZIP entry")
                    if (name == MANIFEST) {
                        verify(copy(zip, null, manifest.fingerprint.size) == manifest.fingerprint, "Invalid backup manifest entry")
                        manifest.checkMetadata(entry)
                        verify(zip.nextEntry == null, "Unexpected ZIP entry after the manifest")
                        break
                    }
                    val file = files[name] ?: throw IOException("Unexpected ZIP entry")
                    val id = name.removePrefix(ATTACHMENTS)
                    verify(id in attachments, "Unexpected attachment entry")
                    File(folder, id).outputStream().use { target ->
                        val output = target.buffered()
                        verify(copy(zip, output, file.fingerprint.size) == file.fingerprint, "Attachment checksum mismatch")
                        output.flush()
                        target.fd.sync()
                    }
                    file.checkMetadata(entry)
                }
                verify(seen.size == files.size + 1, "Missing ZIP entry")
                library
            }
            store.replaceFromBackup(library, checkNotNull(staged))
            committed = true
        } finally {
            if (!committed) staged?.deleteRecursively()
            archive.delete()
        }
    }

    private data class Fingerprint(val size: Long, val digest: String)

    private data class ArchivedFile(val fingerprint: Fingerprint, val metadata: ZipEntry) {
        fun checkMetadata(local: ZipEntry) {
            verify(local.size == metadata.size && local.compressedSize == metadata.compressedSize &&
                local.crc == metadata.crc && local.method == metadata.method, "ZIP entry metadata mismatch")
        }
    }

    private fun readDirectory(archive: File): Pair<Map<String, ArchivedFile>, ArchivedFile> = ZipFile(archive).use { zip ->
        verify(zip.size() in 2..MAX_ATTACHMENTS + 2, "Invalid backup entry count")
        val entries = linkedMapOf<String, ZipEntry>()
        var attachmentBytes = 0L
        for (entry in zip.entries()) {
            val name = entry.name
            val limit = when (name) {
                LIBRARY -> MAX_LIBRARY
                MANIFEST -> MAX_MANIFEST
                else -> {
                    verify(name.startsWith(ATTACHMENTS) && uuid.matches(name.removePrefix(ATTACHMENTS)),
                        "Invalid ZIP entry path")
                    MAX_ATTACHMENT
                }
            }
            val minimum = if (name.startsWith(ATTACHMENTS)) 1L else 0L
            verify(!entry.isDirectory && entry.size in minimum..limit && entry.compressedSize in 0..archive.length() &&
                entry.crc >= 0 && (entry.method == ZipEntry.DEFLATED || entry.method == ZipEntry.STORED),
                "Invalid ZIP entry metadata")
            verify(entries.put(name, entry) == null, "Duplicate ZIP entry")
            if (name.startsWith(ATTACHMENTS)) attachmentBytes += entry.size
        }
        verify(attachmentBytes <= MAX_ATTACHMENT_BYTES && LIBRARY in entries, "Invalid backup contents")
        val manifest = entries.remove(MANIFEST) ?: throw IOException("Missing backup manifest")
        val crc = CRC32()
        val input = CheckedInputStream(zip.getInputStream(manifest), crc)
        val fingerprint = EntryInput(input, manifest.size)
        val json = fingerprint.use { readJson(it) }
        val actual = fingerprint.fingerprint()
        verify(actual.size == manifest.size && crc.value == manifest.crc, "Manifest metadata mismatch")
        verify(json.isJsonObject, "Invalid backup manifest")
        val header = json.asJsonObject
        verify(header.keySet() == setOf("format", "version", "entries") &&
            header.get("format") == JsonPrimitive(FORMAT) && header.get("version").toString() == VERSION.toString(),
            "Unsupported backup format or version")
        val listed = header.get("entries")
        verify(listed.isJsonObject && listed.asJsonObject.keySet() == entries.keys, "Manifest entry list mismatch")
        val files = entries.mapValues { (name, entry) ->
            val item = listed.asJsonObject.get(name)
            verify(item.isJsonObject && item.asJsonObject.keySet() == setOf("size", "sha256"), "Invalid manifest entry")
            val record = item.asJsonObject
            val digest = record.get("sha256")
            verify(record.get("size").toString() == entry.size.toString() && digest.isJsonPrimitive &&
                digest.asJsonPrimitive.isString && sha256.matches(digest.asString), "Invalid manifest checksum or size")
            ArchivedFile(Fingerprint(entry.size, digest.asString), entry)
        }
        files to ArchivedFile(actual, manifest)
    }

    private fun readEntryJson(zip: ZipInputStream, expected: Fingerprint): JsonElement {
        val input = EntryInput(zip, expected.size)
        val json = readJson(input)
        verify(input.fingerprint() == expected, "Library checksum mismatch")
        return json
    }

    private fun readLibrary(json: JsonElement): Library {
        verify(json.isJsonObject && json.asJsonObject.keySet() ==
            setOf("characters", "conversations", "memories", "providers", "searches", "settings"), "Invalid library structure")
        return try {
            val settings = json.asJsonObject.getAsJsonObject("settings")
            val preferredSearch = settings.get("preferredSearch")
            if (preferredSearch != null && !preferredSearch.isJsonNull) {
                verify(SearchService.entries.any { preferredSearch == JsonPrimitive(it.name) }, "Invalid preferred search service")
            }
            for (conversation in json.asJsonObject.getAsJsonArray("conversations")) {
                val row = conversation.asJsonObject
                val summarizedCount = row.get("summarizedCount")
                verify(summarizedCount != null && summarizedCount.isJsonPrimitive && summarizedCount.asJsonPrimitive.isNumber &&
                    summarizedCount.toString().toIntOrNull() != null, "Invalid summarized message count")
                for (message in row.getAsJsonArray("messages")) {
                    for (attachment in message.asJsonObject.getAsJsonArray("attachments")) {
                        val size = attachment.asJsonObject.get("size")
                        verify(size != null && size.isJsonPrimitive && size.asJsonPrimitive.isNumber &&
                            size.toString().toLongOrNull() != null, "Invalid attachment size")
                    }
                }
            }
            gson.fromJson(json, Library::class.java) ?: throw IOException("Missing backup library")
        } catch (_: RuntimeException) {
            throw IOException("Invalid backup library data")
        }
    }

    private fun validate(library: Library): Map<String, Attachment> {
        val characters = ids(present(library.characters)) { present(it).id }
        val conversations = ids(present(library.conversations)) { present(it).id }
        ids(present(library.memories)) { present(it).id }
        val providers = ids(present(library.providers)) { present(it).id }
        val searches = present(library.searches).map { present(present(it).service) }
        verify(searches.toSet().size == searches.size, "Duplicate search service")
        fun provider(id: String?) = verify(id == null || id in providers, "Unknown provider reference")
        val settings = present(library.settings)
        provider(settings.defaultProviderId)
        provider(settings.optionsProviderId)
        verify(settings.preferredSearch == null || settings.preferredSearch in searches, "Unknown search reference")
        for (character in characters.values) {
            present(character.name)
            present(character.prompt)
            verify(present(character.time).matches(clockTime), "Invalid character time")
        }
        for (memory in library.memories) {
            verify(memory.characterId in characters, "Unknown memory character")
            present(memory.text)
            present(memory.category)
            present(memory.source)
        }
        for (config in providers.values) {
            present(config.name)
            present(config.protocol)
            present(config.model)
            present(config.modalities).forEach { present(it) }
            val params = present(config.params)
            present(params.stop).forEach { present(it) }
            verify(listOfNotNull(params.temperature, params.topP, params.frequencyPenalty, params.presencePenalty)
                .all { it.isFinite() }, "Invalid provider parameters")
        }

        val attachments = linkedMapOf<String, Attachment>()
        val messageIds = mutableMapOf<String, Set<String>>()
        val allMessages = mutableSetOf<String>()
        var attachmentBytes = 0L
        for (conversation in conversations.values) {
            verify(conversation.characterId in characters, "Unknown conversation character")
            provider(conversation.providerId)
            provider(conversation.optionsProviderId)
            present(conversation.title)
            present(conversation.summary)
            val messages = present(conversation.messages)
            verify(conversation.summarizedCount in 0..messages.size, "Invalid summarized message count")
            val localMessages = ids(messages) { present(it).id }.keys
            verify(localMessages.all { allMessages.add(it) }, "Duplicate message identifier")
            messageIds[conversation.id] = localMessages
            for (message in messages) {
                val state = present(message.state)
                val optionState = present(message.optionState)
                val options = present(message.options)
                if (present(message.role) == Role.USER) {
                    verify(state == MessageState.COMPLETE && optionState == OptionState.NONE && !message.proactive,
                        "Invalid user message state")
                } else {
                    verify((optionState == OptionState.NONE || state == MessageState.COMPLETE) &&
                        present(message.attachments).isEmpty(), "Invalid assistant message state")
                }
                verify((optionState == OptionState.COMPLETE) == options.isNotEmpty(), "Invalid reply options state")
                present(message.text)
                present(message.error)
                present(message.optionError)
                options.forEach { present(it) }
                present(message.sources).forEach {
                    present(present(it).title)
                    present(it.url)
                    present(it.snippet)
                }
                for ((id, attachment) in ids(present(message.attachments)) { present(it).id }) {
                    verify(attachment.size in 1..MAX_ATTACHMENT, "Invalid attachment size")
                    present(attachment.name)
                    present(attachment.mime)
                    val existing = attachments.putIfAbsent(id, attachment)
                    if (existing == null) {
                        attachmentBytes += attachment.size
                        verify(attachments.size <= MAX_ATTACHMENTS && attachmentBytes <= MAX_ATTACHMENT_BYTES,
                            "Backup exceeds attachment limits")
                    } else {
                        verify(existing == attachment, "Conflicting attachment references")
                    }
                }
            }
        }
        validateBranches(conversations, messageIds)
        return attachments
    }

    private fun validateBranches(conversations: Map<String, Conversation>, messageIds: Map<String, Set<String>>) {
        for (conversation in conversations.values) {
            val origin = conversation.sourceId
            val anchor = conversation.branchMessageId
            verify((origin == null) == (anchor == null), "Incomplete branch origin")
            if (origin == null || anchor == null) continue
            verify(uuid.matches(origin) && uuid.matches(anchor), "Invalid branch identifiers")
            val source = conversations[origin] ?: throw IOException("Unknown branch origin")
            verify(source.characterId == conversation.characterId && anchor in messageIds.getValue(origin),
                "Invalid branch origin")
        }
        val checked = mutableSetOf<String>()
        for (id in conversations.keys) {
            val path = mutableSetOf<String>()
            var current: String? = id
            while (current != null && current !in checked) {
                verify(path.add(current), "Cyclic branch history")
                current = conversations[current]?.sourceId
            }
            checked.addAll(path)
        }
    }

    private fun portable(library: Library): Library = library.copy(
        providers = present(library.providers).map { provider ->
            val config = present(provider)
            val params = present(config.params)
            config.copy(endpoint = redactEndpoint(present(config.endpoint)), params = params.copy(extra = redactExtra(present(params.extra))))
        },
        searches = present(library.searches).map {
            val config = present(it)
            config.copy(endpoint = redactEndpoint(present(config.endpoint)), extra = redactExtra(present(config.extra)))
        },
        conversations = present(library.conversations).map { row ->
            val conversation = present(row)
            conversation.copy(messages = present(conversation.messages).map { item ->
                val message = present(item)
                if (message.state == MessageState.GENERATING || message.optionState == OptionState.GENERATING) {
                    verify(message.role == Role.ASSISTANT, "Invalid generating message role")
                    message.copy(
                        state = if (message.state == MessageState.GENERATING) MessageState.STOPPED else present(message.state),
                        optionState = if (message.optionState == OptionState.GENERATING) OptionState.STOPPED else present(message.optionState),
                    )
                } else message
            })
        },
    )

    private fun secretField(key: String): Boolean {
        val name = key.lowercase(Locale.ROOT).filter { it in 'a'..'z' || it in '0'..'9' }
        return name in secretNames || name.endsWith("apikey") || name.endsWith("apitoken") ||
            name.endsWith("password") || name.endsWith("secret")
    }

    private fun redactExtra(extra: String): String {
        if (extra.isBlank()) return "{}"
        fun redact(value: JsonElement): Boolean = when {
            value.isJsonObject -> {
                val fields = value.asJsonObject.entrySet().iterator()
                var changed = false
                while (fields.hasNext()) {
                    val field = fields.next()
                    if (secretField(field.key)) {
                        fields.remove()
                        changed = true
                    } else if (redact(field.value)) changed = true
                }
                changed
            }
            value.isJsonArray -> value.asJsonArray.count { redact(it) } > 0
            else -> false
        }
        val root = try {
            readJson(extra.reader())
        } catch (_: IOException) {
            return "{}"
        }
        if (!root.isJsonObject) return "{}"
        return if (redact(root)) gson.toJson(root) else extra
    }

    private fun redactEndpoint(endpoint: String): String {
        if (endpoint.isBlank()) return endpoint
        val url = try {
            URI(endpoint.trim())
        } catch (_: java.net.URISyntaxException) {
            throw IOException("Invalid backup endpoint")
        }
        verify((url.scheme.equals("http", ignoreCase = true) || url.scheme.equals("https", ignoreCase = true)) &&
            !url.host.isNullOrEmpty() && (url.port == -1 || url.port in 1..65535), "Invalid backup endpoint")
        val authority = url.rawAuthority
        val queryParts = url.rawQuery?.split('&', ';').orEmpty()
        val publicParts = queryParts.filterNot { part -> secretField(URLDecoder.decode(part.substringBefore('='), "UTF-8")) }
        val query = if (queryParts == publicParts) url.rawQuery else publicParts.filter { it.isNotEmpty() }
            .takeIf { it.isNotEmpty() }?.joinToString("&")
        return buildString {
            append(url.scheme).append("://").append(authority.substringAfterLast('@'))
            append(url.rawPath.orEmpty())
            if (query != null) append('?').append(query)
        }
    }

    private fun readJson(input: InputStream): JsonElement = readJson(InputStreamReader(input, Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)))

    private fun readJson(reader: Reader): JsonElement {
        val json = JsonReader(reader).apply { strictness = Strictness.STRICT }
        var nodes = 0
        fun value(depth: Int): JsonElement {
            verify(depth <= 64 && ++nodes <= MAX_JSON_NODES, "Backup JSON exceeds complexity limits")
            return when (json.peek()) {
                JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                    json.beginObject()
                    while (json.hasNext()) {
                        val name = json.nextName()
                        verify(!has(name), "Duplicate JSON property")
                        add(name, value(depth + 1))
                    }
                    json.endObject()
                }
                JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                    json.beginArray()
                    while (json.hasNext()) add(value(depth + 1))
                    json.endArray()
                }
                JsonToken.STRING -> JsonPrimitive(json.nextString())
                JsonToken.NUMBER -> JsonPrimitive(json.nextString().toBigDecimal())
                JsonToken.BOOLEAN -> JsonPrimitive(json.nextBoolean())
                JsonToken.NULL -> JsonNull.INSTANCE.also { json.nextNull() }
                else -> throw IOException("Invalid backup JSON")
            }
        }
        try {
            val root = value(0)
            verify(json.peek() == JsonToken.END_DOCUMENT, "Unexpected data after backup JSON")
            return root
        } catch (_: RuntimeException) {
            throw IOException("Invalid backup JSON")
        }
    }

    private fun writeJson(value: JsonElement, output: OutputStream) {
        val writer = OutputStreamWriter(output, Charsets.UTF_8)
        gson.toJson(value, writer)
        writer.flush()
    }

    private fun writeEntry(zip: ZipOutputStream, name: String, limit: Long, write: (OutputStream) -> Unit): Fingerprint {
        zip.putNextEntry(ZipEntry(name))
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val output = object : FilterOutputStream(zip) {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                size += length
                verify(size <= limit, "Backup entry exceeds size limit")
                digest.update(bytes, offset, length)
                out.write(bytes, offset, length)
            }

            override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)
        }
        write(output)
        zip.closeEntry()
        return Fingerprint(size, digest.hex())
    }

    private class EntryInput(private val input: InputStream, private val limit: Long) : InputStream() {
        private val digest = MessageDigest.getInstance("SHA-256")
        private var size = 0L

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            val count = input.read(bytes, offset, length)
            if (count > 0) {
                size += count
                verify(size <= limit, "Backup entry exceeds size limit")
                digest.update(bytes, offset, count)
            }
            return count
        }

        override fun read(): Int {
            val byte = ByteArray(1)
            return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 0xff
        }

        override fun close() = input.close()
        fun fingerprint() = Fingerprint(size, digest.hex())
    }

    private fun copy(input: InputStream, output: OutputStream?, limit: Long): Fingerprint {
        val source = EntryInput(input, limit)
        transfer(source, output)
        return source.fingerprint()
    }

    private fun transfer(input: InputStream, output: OutputStream?, limit: Long = Long.MAX_VALUE) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var size = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            size += count
            verify(size <= limit, "Backup entry exceeds size limit")
            output?.write(buffer, 0, count)
        }
    }

    private fun MessageDigest.hex(): String = digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }

    private fun <T> ids(items: List<T>, id: (T) -> String): Map<String, T> = linkedMapOf<String, T>().apply {
        for (item in items) {
            val key = present(id(item))
            verify(uuid.matches(key) && put(key, item) == null, "Invalid or duplicate record identifier")
        }
    }

    private fun safUri(uri: Uri) = verify(uri.scheme == ContentResolver.SCHEME_CONTENT, "Select a backup document through Android")

    private fun <T : Any> present(value: T?): T = value ?: throw IOException("Missing required library data")

    private fun verify(valid: Boolean, message: String) {
        if (!valid) throw IOException(message)
    }
}
