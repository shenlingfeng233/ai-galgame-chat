package com.ai.galgame.chat

import android.util.Base64
import android.util.Xml
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

data class ModelTurn(val role: String, val text: String, val media: List<ModelMedia> = emptyList())
data class ModelMedia(val attachment: Attachment, val bytes: ByteArray)

class NetworkException(message: String, val partialText: String = "") : IOException(message)

fun Protocol.defaultEndpoint(): String = when (this) {
    Protocol.OPENAI -> "https://api.openai.com/v1/chat/completions"
    Protocol.GEMINI -> "https://generativelanguage.googleapis.com/v1beta"
    Protocol.ANTHROPIC -> "https://api.anthropic.com/v1/messages"
}

fun SearchService.defaultEndpoint(): String = when (this) {
    SearchService.TAVILY -> "https://api.tavily.com/search"
    SearchService.BRAVE -> "https://api.search.brave.com/res/v1/web/search"
    SearchService.EXA -> "https://api.exa.ai/search"
}

object Network {
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    suspend fun generate(
        provider: Provider,
        key: String,
        system: String,
        turns: List<ModelTurn>,
        stream: Boolean = false,
        includeCurrentDate: Boolean = false,
        onReasoning: suspend (String) -> Unit = {},
        onDelta: suspend (String) -> Unit = {},
    ): String {
        val caller = currentCoroutineContext().minusKey(Job)
        val model = provider.model.trim()
        if (model.isEmpty()) throw NetworkException("请输入模型名称。")
        val request = withContext(Dispatchers.IO) {
            val url = modelEndpoint(provider, model, stream)
            val body = try {
                modelBody(provider, model, system, turns, stream, includeCurrentDate)
            } catch (_: JSONException) {
                throw NetworkException("模型参数无效。")
            }
            val builder = Request.Builder().url(url)
                .header("Accept", if (stream) "text/event-stream" else "application/json")
                .post(body.toString().toRequestBody(jsonType))
            when (provider.protocol) {
                Protocol.OPENAI -> builder.header("Authorization", "Bearer ${credential(key)}")
                Protocol.GEMINI -> builder.header("x-goog-api-key", credential(key))
                Protocol.ANTHROPIC -> builder.header("x-api-key", credential(key))
                    .header("anthropic-version", "2023-06-01")
            }
            builder.build()
        }

        val received = StringBuilder()
        val thinking = StringBuilder()
        suspend fun emit(text: String) {
            if (text.isEmpty()) return
            currentCoroutineContext().ensureActive()
            if (text.length > MAX_OUTPUT - received.length) {
                throw NetworkException("模型回复超过大小限制。")
            }
            received.append(text)
            if (stream) withContext(caller) { onDelta(text) }
        }
        suspend fun emitThinking(text: String) {
            if (text.isEmpty() || thinking.length >= MAX_REASONING) return
            val fragment = text.take(MAX_REASONING - thinking.length)
            thinking.append(fragment)
            if (stream) withContext(caller) { onReasoning(fragment) }
        }

        return try {
            exchange(request) { response ->
                val subtype = response.body?.contentType()?.subtype.orEmpty()
                if (stream && subtype != "json" && !subtype.endsWith("+json")) {
                    readEvents(response, provider.protocol, ::emit, ::emitThinking)
                } else {
                    val payload = readJson(response)
                    checkApiError(payload)
                    val output = modelOutput(provider.protocol, payload, streaming = false)
                    emitThinking(output.reasoning)
                    emit(output.text)
                    if (output.blocked) throw NetworkException("模型拦截了本次回复。")
                }
                if (received.isEmpty()) throw NetworkException("模型未返回文本。")
                received.toString()
            }
        } catch (error: NetworkException) {
            if (received.isEmpty()) throw error
            throw NetworkException(error.message ?: "模型请求失败。", received.toString())
        }
    }

    suspend fun listModels(provider: Provider, key: String): List<RemoteModel> {
        val secret = credential(key)
        val output = LinkedHashMap<String, RemoteModel>()
        var cursor: String? = null
        repeat(5) {
            val request = withContext(Dispatchers.IO) { modelListRequest(provider, secret, cursor) }
            val (models, next) = exchange(request) { response ->
            val payload = readJson(response)
            checkApiError(payload)
            val entries = when (provider.protocol) {
                Protocol.OPENAI -> payload.optJSONArray("data")?.objects()
                    ?: throw NetworkException("模型服务返回的列表格式无效。")
                Protocol.GEMINI -> payload.optJSONArray("models")?.objects()
                    ?: throw NetworkException("模型服务返回的列表格式无效。")
                Protocol.ANTHROPIC -> payload.optJSONArray("data")?.objects()
                    ?: throw NetworkException("模型服务返回的列表格式无效。")
            }
            val models = entries.mapNotNull { model ->
                val id = when (provider.protocol) {
                    Protocol.GEMINI -> model.string("name").removePrefix("models/")
                    else -> model.string("id")
                }.trim().take(160)
                if (id.isBlank() || id.any { it.isISOControl() }) return@mapNotNull null
                if (provider.protocol == Protocol.GEMINI) {
                    val methods = model.optJSONArray("supportedGenerationMethods")
                    if (methods != null && (0 until methods.length()).none { methods.optString(it) == "generateContent" }) return@mapNotNull null
                }
                val label = model.string("displayName").ifBlank { model.string("name") }.ifBlank { id }
                RemoteModel(id, label.take(160))
            }.toList()
            val nextCursor = when (provider.protocol) {
                Protocol.GEMINI -> payload.string("nextPageToken")
                Protocol.OPENAI -> if (payload.optBoolean("has_more")) payload.string("last_id") else ""
                Protocol.ANTHROPIC -> if (payload.optBoolean("has_more")) payload.string("last_id") else ""
            }.takeIf(String::isNotBlank)
            models to nextCursor
            }
            models.forEach { output.putIfAbsent(it.id.lowercase(), it) }
            cursor = next
            if (cursor == null) return output.values.sortedBy { it.displayName.lowercase() }
        }
        return output.values.sortedBy { it.displayName.lowercase() }
    }

    suspend fun search(config: SearchConfig, key: String, query: String): List<Source> {
        if (query.isBlank()) throw NetworkException("请输入搜索关键词。")
        val request = withContext(Dispatchers.IO) {
            try {
                searchRequest(config, credential(key), query)
            } catch (_: JSONException) {
                throw NetworkException("搜索参数无效。")
            }
        }
        return exchange(request) { response ->
            val payload = readJson(response)
            checkApiError(payload)
            val results = if (config.service == SearchService.BRAVE) {
                if (payload.has("web")) {
                    payload.optJSONObject("web")?.optJSONArray("results")
                        ?: throw NetworkException("搜索服务返回的结果格式无效。")
                } else if (payload.opt("type") == "search") JSONArray() else null
            } else {
                payload.optJSONArray("results")
            } ?: throw NetworkException("搜索服务返回的结果格式无效。")

            results.objects().take(50).mapNotNull { item ->
                val url = item.string("url").toHttpUrlOrNull() ?: return@mapNotNull null
                if (url.username.isNotEmpty() || url.password.isNotEmpty()) return@mapNotNull null
                val snippet = when (config.service) {
                    SearchService.TAVILY -> item.string("content").ifBlank { item.string("raw_content") }
                    SearchService.BRAVE -> item.string("description")
                    SearchService.EXA -> item.string("text").ifBlank { item.string("summary") }
                        .ifBlank { item.optJSONArray("highlights").strings().joinToString("\n") }
                }
                Source(item.string("title").ifBlank { url.host }.take(500), url.toString(), snippet.take(4_000))
            }.toList()
        }
    }

    private suspend fun <T> exchange(request: Request, read: suspend (Response) -> T): T = coroutineScope {
        val call = client.newCall(request)
        // Keep cancellation attached to the call until the response body has been consumed.
        val cancelCall = launch(start = CoroutineStart.UNDISPATCHED) {
            suspendCancellableCoroutine<Unit> { it.invokeOnCancellation { call.cancel() } }
        }
        try {
            withContext(Dispatchers.IO) {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw httpError(response.code)
                    read(response)
                }
            }
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            if (error is NetworkException) throw error
            throw NetworkException("网络连接失败或服务响应中断，请重试。")
        } finally {
            cancelCall.cancel()
        }
    }

    private fun searchRequest(config: SearchConfig, key: String, query: String): Request {
        val service = config.service
        val defaults = endpoint(service.defaultEndpoint(), service.defaultEndpoint())
        val url = endpoint(config.endpoint, service.defaultEndpoint()).newBuilder()
        if (url.build().encodedPath == "/") url.encodedPath(defaults.encodedPath)
        val extra = parameters(config.extra)
        val builder = Request.Builder().header("Accept", "application/json")
        return when (service) {
            SearchService.TAVILY -> builder.url(url.build()).header("Authorization", "Bearer $key")
                .post(extra.apply { remove("api_key"); put("query", query) }.toString().toRequestBody(jsonType))
                .build()
            SearchService.BRAVE -> {
                if (url.build().encodedPath.trimEnd('/') == "/res/v1") url.encodedPath(defaults.encodedPath)
                for (name in extra.keys()) {
                    if (name == "q" || name == "query" || name == "api_key") continue
                    val value = extra.get(name)
                    if (value == JSONObject.NULL) continue
                    if (value !is String && value !is Number && value !is Boolean) {
                        throw NetworkException("Brave 搜索参数仅支持字符串、数字和布尔值。")
                    }
                    url.setQueryParameter(name, value.toString())
                }
                if (url.build().queryParameter("text_decorations") == null) {
                    url.addQueryParameter("text_decorations", "false")
                }
                builder.url(url.setQueryParameter("q", query).build())
                    .header("X-Subscription-Token", key).get().build()
            }
            SearchService.EXA -> {
                if (!extra.has("contents")) extra.put("contents", obj("text" to obj("maxCharacters" to 1200)))
                builder.url(url.build()).header("x-api-key", key)
                    .post(extra.put("query", query).toString().toRequestBody(jsonType)).build()
            }
        }
    }
}

private fun endpoint(configured: String, default: String): HttpUrl {
    val url = configured.trim().ifEmpty { default }.toHttpUrlOrNull()
    if (url == null || !url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) {
        throw NetworkException("请输入有效的 HTTPS 地址，地址中不能包含登录凭据或片段。")
    }
    return url
}

private fun modelEndpoint(provider: Provider, model: String, stream: Boolean): HttpUrl {
    val protocol = provider.protocol
    val url = endpoint(provider.endpoint, protocol.defaultEndpoint())
    val path = url.encodedPath.trimEnd('/')
    val base = url.newBuilder()
    return when (protocol) {
        Protocol.OPENAI -> base.encodedPath(when {
            path.isEmpty() -> "/v1/chat/completions"
            path.endsWith("/chat/completions") -> path
            else -> "$path/chat/completions"
        }).build()
        Protocol.ANTHROPIC -> base.encodedPath(when {
            path.isEmpty() -> "/v1/messages"
            path.endsWith("/messages") -> path
            else -> "$path/messages"
        }).build()
        Protocol.GEMINI -> {
            val modelName = model.removePrefix("models/")
            if (!modelName.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*"))) {
                throw NetworkException("请输入有效的 Gemini 模型 ID。")
            }
            val prefix = when {
                path.isEmpty() -> "/v1beta/models"
                path.endsWith("/models") -> path
                GEMINI_MODEL_PATH.containsMatchIn(path) -> path.substringBeforeLast('/')
                else -> "$path/models"
            }
            val method = if (stream) "streamGenerateContent" else "generateContent"
            base.encodedPath("$prefix/$modelName:$method").removeAllQueryParameters("alt")
            if (stream) base.addQueryParameter("alt", "sse")
            base.build()
        }
    }
}

private fun modelListRequest(provider: Provider, key: String, cursor: String?): Request {
    val protocol = provider.protocol
    val url = endpoint(provider.endpoint, protocol.defaultEndpoint())
    val path = url.encodedPath.trimEnd('/')
    val target = url.newBuilder()
    var listUrl = when (protocol) {
        Protocol.OPENAI -> {
            val prefix = when {
                path.isEmpty() -> "/v1/models"
                path.endsWith("/chat/completions") -> path.removeSuffix("/chat/completions") + "/models"
                path.endsWith("/completions") -> path.removeSuffix("/completions") + "/models"
                path.endsWith("/models") -> path
                else -> "$path/models"
            }
            target.encodedPath(prefix).build()
        }
        Protocol.ANTHROPIC -> {
            val prefix = when {
                path.isEmpty() -> "/v1/models"
                path.endsWith("/messages") -> path.removeSuffix("/messages") + "/models"
                path.endsWith("/models") -> path
                else -> "$path/models"
            }
            target.encodedPath(prefix).build()
        }
        Protocol.GEMINI -> {
            val prefix = when {
                path.isEmpty() -> "/v1beta/models"
                path.endsWith("/models") -> path
                GEMINI_MODEL_PATH.containsMatchIn(path) -> path.substringBeforeLast('/')
                else -> "$path/models"
            }
            target.encodedPath(prefix).build()
        }
    }
    if (cursor != null) listUrl = listUrl.newBuilder().addQueryParameter(when (protocol) {
        Protocol.GEMINI -> "pageToken"
        Protocol.OPENAI -> "after"
        Protocol.ANTHROPIC -> "after_id"
    }, cursor.take(1000)).build()
    val builder = Request.Builder().url(listUrl).header("Accept", "application/json").get()
    when (protocol) {
        Protocol.OPENAI -> builder.header("Authorization", "Bearer $key")
        Protocol.GEMINI -> builder.header("x-goog-api-key", key)
        Protocol.ANTHROPIC -> builder.header("x-api-key", key).header("anthropic-version", "2023-06-01")
    }
    return builder.build()
}

private val GEMINI_MODEL_PATH = Regex("/models/[^/]+$")

private fun credential(key: String): String {
    val value = key.trim()
    if (value.isEmpty() || value.any { it !in '!'..'~' }) throw NetworkException("请输入有效的 API 密钥。")
    return value
}

private fun httpError(code: Int): NetworkException {
    val explanation = when (code) {
        in 300..399 -> "已禁止重定向，请检查服务地址。"
        400, 422 -> "服务拒绝了请求，请检查参数、模型或附件。"
        401, 403 -> "请检查 API 密钥及其权限。"
        402 -> "请检查服务账户余额或计费设置。"
        404 -> "请检查服务地址及模型名称。"
        408, 504 -> "请求超时，请重试。"
        413 -> "请求过大，请减少附件数量或大小。"
        429 -> "请求过于频繁或已达到服务配额。"
        in 500..599 -> "服务暂时不可用，请重试。"
        else -> "服务拒绝了请求。"
    }
    return NetworkException("HTTP $code：$explanation")
}

private fun obj(vararg values: Pair<String, Any>): JSONObject = JSONObject().apply {
    for ((name, value) in values) put(name, value)
}

private fun JSONObject.string(name: String): String = opt(name) as? String ?: ""
private fun JSONArray?.objects(): Sequence<JSONObject> = sequence {
    if (this@objects != null) for (index in 0 until length()) optJSONObject(index)?.let { yield(it) }
}

private fun JSONArray?.strings(): Sequence<String> = sequence {
    if (this@strings != null) for (index in 0 until length()) (opt(index) as? String)?.let { yield(it) }
}

private fun parameters(raw: String): JSONObject = if (raw.isBlank()) JSONObject() else try {
    parseObject(raw)
} catch (_: JSONException) {
    throw NetworkException("额外参数必须是 JSON 对象。")
}

private fun parseObject(raw: String): JSONObject {
    val tokens = JSONTokener(raw)
    val value = tokens.nextValue()
    if (value !is JSONObject || tokens.nextClean() != '\u0000' || tokens.more()) {
        throw JSONException("Expected an object")
    }
    return value
}

private fun payloadObject(raw: String): JSONObject = try {
    parseObject(raw)
} catch (_: JSONException) {
    throw NetworkException("服务返回了无效的 JSON。")
}

private const val MAX_JSON = 4L * 1024 * 1024
private const val MAX_EVENT = 1024L * 1024
private const val MAX_OUTPUT = 2 * 1024 * 1024
private const val MAX_REASONING = 32_000

private fun readJson(response: Response): JSONObject {
    val source = response.body?.source() ?: throw NetworkException("服务返回了空响应。")
    if (source.request(MAX_JSON + 1)) throw NetworkException("服务响应超过大小限制。")
    return payloadObject(source.readUtf8())
}

private fun checkApiError(payload: JSONObject, isErrorEvent: Boolean = false) {
    val error = payload.opt("error")
    if (!isErrorEvent && payload.opt("type") != "error" && (error == null || error == JSONObject.NULL)) return
    val details = error as? JSONObject ?: payload
    val code = details.optInt("code", -1)
    if (code in 400..599) throw httpError(code)
    throw when (details.string("type").ifEmpty { details.string("status") }) {
        "authentication_error", "permission_error", "UNAUTHENTICATED", "PERMISSION_DENIED" -> httpError(403)
        "not_found_error", "NOT_FOUND" -> httpError(404)
        "rate_limit_error", "RESOURCE_EXHAUSTED" -> httpError(429)
        "overloaded_error", "UNAVAILABLE" -> httpError(503)
        "invalid_request_error", "INVALID_ARGUMENT" -> httpError(400)
        else -> NetworkException("服务返回错误，请检查配置或重试。")
    }
}

private data class ModelOutput(val text: String = "", val reasoning: String = "", val finished: Boolean = false, val blocked: Boolean = false)

private fun modelOutput(protocol: Protocol, payload: JSONObject, streaming: Boolean): ModelOutput = when (protocol) {
    Protocol.OPENAI -> {
        val choice = payload.optJSONArray("choices")?.optJSONObject(0)
        val message = choice?.optJSONObject(if (streaming) "delta" else "message")
        val content = message?.opt("content")
        val text = when (content) {
            is String -> content
            is JSONArray -> content.objects().filter { it.string("type") == "text" }
                .joinToString("") { it.string("text") }
            else -> ""
        }
        val reasoningValue = message?.opt("reasoning_content")
        val reasoning = when (reasoningValue) {
            is String -> reasoningValue
            is JSONArray -> reasoningValue.objects().joinToString("") { it.string("text") }
            else -> message?.string("reasoning").orEmpty()
        }
        ModelOutput(text, reasoning, blocked = choice?.opt("finish_reason") == "content_filter" ||
            !message?.string("refusal").isNullOrEmpty())
    }
    Protocol.GEMINI -> {
        val candidate = payload.optJSONArray("candidates")?.optJSONObject(0)
        val parts = candidate?.optJSONObject("content")?.optJSONArray("parts").objects().toList()
        val text = parts.filterNot { it.optBoolean("thought") }.joinToString("") { it.string("text") }
        val reasoning = parts.filter { it.optBoolean("thought") }.joinToString("") { it.string("text") }
        val finish = candidate?.string("finishReason").orEmpty()
        val block = payload.optJSONObject("promptFeedback")?.string("blockReason").orEmpty()
        ModelOutput(text, reasoning, finish.isNotEmpty() && finish != "FINISH_REASON_UNSPECIFIED",
            (block.isNotEmpty() && block != "BLOCK_REASON_UNSPECIFIED") || finish in GEMINI_BLOCKS)
    }
    Protocol.ANTHROPIC -> {
        if (streaming) when (payload.string("type")) {
            "content_block_start" -> ModelOutput(anthropicText(payload.optJSONObject("content_block")))
            "content_block_delta" -> {
                val delta = payload.optJSONObject("delta")
                ModelOutput(
                    text = if (delta?.opt("type") == "text_delta") delta.string("text") else "",
                    reasoning = if (delta?.opt("type") == "thinking_delta") delta.string("thinking") else "",
                )
            }
            "message_delta" -> ModelOutput(blocked = payload.optJSONObject("delta")?.opt("stop_reason") == "refusal")
            "message_stop" -> ModelOutput(finished = true)
            else -> ModelOutput()
        } else {
            val blocks = payload.optJSONArray("content").objects().toList()
            ModelOutput(blocks.joinToString("") { anthropicText(it) },
                blocks.filter { it.opt("type") == "thinking" || it.opt("type") == "reasoning" }
                    .joinToString("") { it.string("thinking").ifBlank { it.string("text") } },
                blocked = payload.opt("stop_reason") == "refusal")
        }
    }
}

private val GEMINI_BLOCKS = setOf("SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII",
    "IMAGE_SAFETY", "IMAGE_PROHIBITED_CONTENT", "IMAGE_RECITATION", "MODEL_ARMOR")

private fun anthropicText(block: JSONObject?): String = if (block?.opt("type") == "text") block.string("text") else ""

private suspend fun readEvents(
    response: Response,
    protocol: Protocol,
    emit: suspend (String) -> Unit,
    emitReasoning: suspend (String) -> Unit,
) {
    val source = response.body?.source() ?: throw NetworkException("服务返回了空响应。")
    val data = StringBuilder()
    var event = ""
    var firstLine = true
    var geminiFinished = false
    while (!source.exhausted()) {
        currentCoroutineContext().ensureActive()
        val rawLine = source.readUtf8LineStrict(MAX_EVENT)
        val line = if (firstLine) rawLine.removePrefix("\uFEFF") else rawLine
        firstLine = false
        if (line.isEmpty()) {
            if (data.isNotEmpty()) {
                val value = data.toString().trim()
                if (protocol == Protocol.OPENAI && event != "error" && value == "[DONE]") return
                val payload = payloadObject(value)
                checkApiError(payload, event == "error")
                val output = modelOutput(protocol, payload, streaming = true)
                emitReasoning(output.reasoning)
                emit(output.text)
                if (output.blocked) throw NetworkException("模型拦截了本次回复。")
                if (output.finished) {
                    if (protocol == Protocol.ANTHROPIC) return
                    geminiFinished = true
                }
            } else if (event == "error") {
                throw NetworkException("流式服务返回错误。")
            }
            data.setLength(0)
            event = ""
        } else if (!line.startsWith(':')) {
            when (line.substringBefore(':')) {
                "event" -> event = line.substringAfter(':', "").removePrefix(" ")
                "data" -> {
                    val field = line.substringAfter(':', "").removePrefix(" ")
                    if (data.length + field.length + 1 > MAX_EVENT) {
                        throw NetworkException("流式事件超过大小限制。")
                    }
                    data.append(field).append('\n')
                }
            }
        }
    }
    if (!geminiFinished || data.isNotEmpty() || event == "error") {
        throw NetworkException("模型回复尚未完成，流式连接已结束，请重试。")
    }
}

private val CURRENT_TIME_FORMAT = DateTimeFormatter.ofPattern("MM-dd-uuuu HH:mm", Locale.ROOT)

private suspend fun modelBody(
    provider: Provider,
    model: String,
    system: String,
    turns: List<ModelTurn>,
    stream: Boolean,
    includeCurrentDate: Boolean,
): JSONObject {
    val protocol = provider.protocol
    val modelId = model.lowercase(Locale.ROOT)
    val capability = ModelCatalog.capability(provider)
    val reasoning = ModelCatalog.reasoningConfig(provider, capability)
    val openAiReasoning = protocol == Protocol.OPENAI &&
        (OPENAI_REASONING.containsMatchIn(modelId) || capability?.let { it.vendor == "OpenAI" && it.reasoningSupported &&
            !it.apiId.startsWith("gpt-oss-") } == true)
    val messages = JSONArray()
    if (protocol == Protocol.OPENAI && system.isNotBlank()) {
        val instructionRole = if (openAiReasoning && !modelId.startsWith("o1-preview") &&
            !modelId.startsWith("o1-mini")) "developer" else "system"
        messages.put(obj("role" to instructionRole, "content" to system))
    }
    var totalBytes = 0L
    var totalMedia = 0
    val dateTurnIndex = if (includeCurrentDate) turns.indexOfLast { it.role == "user" } else -1
    for ((index, turn) in turns.withIndex()) {
        currentCoroutineContext().ensureActive()
        if (turn.role != "user" && turn.role != "assistant") throw NetworkException("消息角色无效。")
        val native = mutableListOf<JSONObject>()
        val text = StringBuilder(turn.text)
        for (media in turn.media) {
            val file = media.attachment
            AttachmentSupport.problem(provider, file)?.let { throw NetworkException(it) }
            if (media.bytes.size.toLong() != file.size) throw NetworkException("附件大小已变化，请重新添加。")
            totalBytes += media.bytes.size
            if (++totalMedia > 32 || totalBytes > MAX_TOTAL_MEDIA) {
                throw NetworkException("附件数量超过 32 个或总大小超过 12 MiB。")
            }
            val format = attachmentFormat(file) ?: throw NetworkException("不支持此附件格式。")
            if (format.kind == MediaKind.TEXT || format.kind == MediaKind.OFFICE) {
                val extracted = if (format.kind == MediaKind.TEXT) plainText(media.bytes) else officeText(format.mime, media.bytes)
                if (extracted.isBlank()) throw NetworkException("附件中没有可读取的文本。")
                val name = file.name.replace(Regex("[\\r\\n\\p{Cntrl}]"), " ").take(200)
                text.append("\n\n[Attachment: ").append(name).append("]\n")
                    .append(extracted).append("\n[End attachment]")
            } else {
                if (turn.role != "user") throw NetworkException("此类附件只能通过用户消息发送。")
                native += nativePart(protocol, file.name, format, media.bytes)
            }
        }
        val timestamp = if (index == dateTurnIndex) LocalDateTime.now().format(CURRENT_TIME_FORMAT) else null
        if (timestamp != null && native.isEmpty()) {
            if (text.isNotEmpty()) text.append("\n\n")
            text.append(timestamp)
        }
        val content = text.toString()
        val parts = JSONArray()
        if (content.isNotEmpty() || native.isEmpty()) parts.put(textPart(protocol, content))
        for (part in native) parts.put(part)
        if (timestamp != null && native.isNotEmpty()) parts.put(textPart(protocol, timestamp))
        messages.put(when (protocol) {
            Protocol.OPENAI -> obj("role" to turn.role, "content" to if (native.isEmpty()) content else parts)
            Protocol.GEMINI -> obj("role" to if (turn.role == "assistant") "model" else "user", "parts" to parts)
            Protocol.ANTHROPIC -> obj("role" to turn.role, "content" to parts)
        })
    }

    val params = provider.params
    val body = parameters(params.extra)
    if (protocol != Protocol.GEMINI) applyReasoning(body, protocol, capability?.vendor, reasoning)
    when (protocol) {
        Protocol.OPENAI -> {
            if (!openAiReasoning) {
                params.temperature?.let { body.put("temperature", it) }
                params.topP?.let { body.put("top_p", it) }
                params.frequencyPenalty?.let { body.put("frequency_penalty", it) }
                params.presencePenalty?.let { body.put("presence_penalty", it) }
                if (params.stop.isNotEmpty()) body.put("stop", JSONArray(params.stop))
                params.seed?.let { body.put("seed", it) }
            }
            if (OPENAI_AUDIO.containsMatchIn(modelId) && !body.has("modalities")) {
                body.put("modalities", JSONArray().put("text"))
            }
            params.maxTokens?.let {
                body.remove("max_tokens")
                body.remove("max_completion_tokens")
                body.put(if (openAiReasoning || modelId.startsWith("gpt-4o") || modelId.startsWith("gpt-4.1")) {
                    "max_completion_tokens"
                } else "max_tokens", it)
            }
            if (!stream) body.remove("stream_options")
            body.put("model", model).put("messages", messages).put("stream", stream)
        }
        Protocol.GEMINI -> {
            val generation = body.opt("generationConfig") ?: body.remove("generation_config") ?: JSONObject()
            body.remove("generation_config")
            if (generation !is JSONObject) {
                throw NetworkException("Gemini 的 generationConfig 必须是 JSON 对象。")
            }
            if (capability?.reasoningSupported == true && capability.parameter == "thinking_level") {
                val thinking = generation.optJSONObject("thinkingConfig")
                    ?: generation.optJSONObject("thinking_config") ?: JSONObject()
                generation.remove("thinking_config")
                if (reasoning?.parameter == "thinking_level") {
                    thinking.remove("thinking_level")
                    thinking.remove("thinkingLevel")
                    thinking.remove("thinking_budget")
                    thinking.remove("thinkingBudget")
                    if (reasoning.effort == "none") thinking.put("thinkingBudget", 0)
                    else thinking.put("thinkingLevel", reasoning.effort.uppercase(Locale.ROOT))
                }
                thinking.remove("include_thoughts")
                thinking.put("includeThoughts", reasoning?.effort != "none")
                generation.put("thinkingConfig", thinking)
            }
            params.temperature?.let { generation.put("temperature", it) }
            params.topP?.let { generation.put("topP", it) }
            params.maxTokens?.let { generation.put("maxOutputTokens", it) }
            params.frequencyPenalty?.let { generation.put("frequencyPenalty", it) }
            params.presencePenalty?.let { generation.put("presencePenalty", it) }
            if (params.stop.isNotEmpty()) generation.put("stopSequences", JSONArray(params.stop))
            params.seed?.let { generation.put("seed", it) }
            if (generation.length() > 0) body.put("generationConfig", generation)
            body.remove("system_instruction")
            body.remove("systemInstruction")
            if (system.isNotBlank()) body.put("systemInstruction", obj("parts" to JSONArray().put(obj("text" to system))))
            body.put("contents", messages)
        }
        Protocol.ANTHROPIC -> {
            val sampling = !ANTHROPIC_NO_SAMPLING.containsMatchIn(modelId)
            if (sampling && body.optJSONObject("thinking")?.opt("type") !in setOf("enabled", "adaptive")) {
                if (params.temperature != null) {
                    body.remove("top_p")
                    body.put("temperature", params.temperature)
                } else if (params.topP != null) {
                    body.remove("temperature")
                    body.put("top_p", params.topP)
                }
            }
            if (params.stop.isNotEmpty()) body.put("stop_sequences", JSONArray(params.stop))
            if (params.maxTokens != null || !body.has("max_tokens")) body.put("max_tokens", params.maxTokens ?: 4096)
            body.remove("system")
            if (system.isNotBlank()) body.put("system", system)
            body.put("model", model).put("messages", messages).put("stream", stream)
        }
    }
    return body
}

private fun applyReasoning(body: JSONObject, protocol: Protocol, vendor: String?, reasoning: ReasoningConfig?) {
    reasoning ?: return
    val effort = reasoning.effort
    when (reasoning.parameter) {
        "reasoning.effort" -> if (vendor == "OpenAI") {
            body.remove("reasoning")
            body.put("reasoning_effort", effort)
        } else body.put("reasoning", (body.optJSONObject("reasoning") ?: JSONObject()).put("effort", effort))
        "output_config.effort", "reasoning_effort / output_config.effort" -> {
            if (protocol == Protocol.ANTHROPIC) {
                val output = body.optJSONObject("output_config") ?: JSONObject()
                if (effort == "none") {
                    body.put("thinking", obj("type" to "disabled"))
                    output.remove("effort")
                } else {
                    body.put("thinking", obj("type" to "adaptive", "display" to "summarized"))
                    output.put("effort", effort)
                }
                if (output.length() == 0) body.remove("output_config") else body.put("output_config", output)
            } else body.put("reasoning_effort", effort)
        }
        "thinking.type + reasoning_effort", "reasoning_effort + thinking.type" -> {
            val enabled = !effort.equals("none", ignoreCase = true)
            body.put("thinking", JSONObject().put("type", if (enabled) "enabled" else "disabled"))
            if (enabled) body.put("reasoning_effort", effort) else body.remove("reasoning_effort")
        }
        "reasoning_effort + enable_thinking" -> {
            val enabled = !effort.equals("none", ignoreCase = true)
            body.put("enable_thinking", enabled)
            if (enabled) body.put("reasoning_effort", effort) else body.remove("reasoning_effort")
        }
        "enable_thinking" -> body.put("enable_thinking", !effort.equals("none", ignoreCase = true))
        "thinking.type", "thinking.type + reasoning.effort" -> {
            body.put("thinking", obj("type" to if (effort == "none") "disabled" else "enabled"))
            if (reasoning.parameter.endsWith("reasoning.effort")) {
                if (effort == "none") body.remove("reasoning")
                else body.put("reasoning", (body.optJSONObject("reasoning") ?: JSONObject()).put("effort", effort))
            }
        }
        "chat_template_kwargs.reasoning_effort" -> {
            val template = body.optJSONObject("chat_template_kwargs") ?: JSONObject()
            val value = if (effort.equals("none", ignoreCase = true)) "no_think" else effort
            body.put("chat_template_kwargs", template.put("reasoning_effort", value))
        }
        "chat_template_kwargs.enable_thinking" -> {
            val template = body.optJSONObject("chat_template_kwargs") ?: JSONObject()
            body.put("chat_template_kwargs", template.put("enable_thinking", !effort.equals("none", ignoreCase = true)))
        }
        "reasoning" -> body.put("reasoning", !effort.equals("none", ignoreCase = true))
        "thinking_level" -> if (protocol == Protocol.OPENAI) body.put("reasoning_effort", effort)
        "reasoning_effort" -> body.put("reasoning_effort", effort)
        "prompt_mode" -> if (protocol == Protocol.OPENAI) body.put("prompt_mode", effort)
    }
}

private val OPENAI_REASONING = Regex("^(?:o[1-9](?:-|$)|gpt-5(?:[.\\-]|$))")
private val ANTHROPIC_NO_SAMPLING = Regex("^claude-(?:opus|sonnet)-4-(?:[7-9]|[1-9][0-9]+)(?:-|$)")

private fun textPart(protocol: Protocol, text: String): JSONObject = when (protocol) {
    Protocol.GEMINI -> obj("text" to text)
    else -> obj("type" to "text", "text" to text)
}

private fun nativePart(protocol: Protocol, name: String, format: MediaFormat, bytes: ByteArray): JSONObject {
    val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
    val mime = format.mime
    return when (protocol) {
        Protocol.OPENAI -> when (format.kind) {
            MediaKind.IMAGE -> obj("type" to "image_url", "image_url" to obj("url" to "data:$mime;base64,$encoded"))
            MediaKind.AUDIO -> obj("type" to "input_audio", "input_audio" to
                obj("data" to encoded, "format" to if (mime == "audio/wav") "wav" else "mp3"))
            MediaKind.PDF -> obj("type" to "file", "file" to obj("filename" to name, "file_data" to "data:$mime;base64,$encoded"))
            else -> throw NetworkException("OpenAI Chat Completions 不支持此附件格式。")
        }
        Protocol.GEMINI -> obj("inlineData" to obj("mimeType" to mime, "data" to encoded))
        Protocol.ANTHROPIC -> obj("type" to if (format.kind == MediaKind.PDF) "document" else "image",
            "source" to obj("type" to "base64", "media_type" to mime, "data" to encoded))
    }
}

private const val MIB = 1024L * 1024
internal const val MAX_TOTAL_MEDIA = 12 * MIB
private const val MAX_EXTRACTED = 32_000
private const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
private const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
private const val PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation"

private enum class MediaKind { TEXT, OFFICE, IMAGE, AUDIO, VIDEO, PDF }
private data class MediaFormat(val kind: MediaKind, val mime: String)

object AttachmentSupport {
    fun problem(provider: Provider, attachment: Attachment): String? {
        if (attachment.size <= 0) return "附件为空或无法确定其大小。"
        val format = attachmentFormat(attachment) ?: return "不支持此附件格式。"
        val limit = when (format.kind) {
            MediaKind.TEXT -> MIB
            MediaKind.OFFICE -> 4 * MIB
            MediaKind.IMAGE -> if (provider.protocol == Protocol.ANTHROPIC) 3 * MIB + MIB * 3 / 4 else 10 * MIB
            else -> 10 * MIB
        }
        if (attachment.size > limit) return "附件超过 ${limit.toDouble() / MIB} MiB 的大小限制。"
        val kind = format.kind
        if (kind == MediaKind.TEXT || kind == MediaKind.OFFICE) return null
        val capability = ModelCatalog.capability(provider)
        val modality = kind.name.lowercase(Locale.ROOT)
        if (capability != null && modality !in ModelCatalog.attachmentModalities(capability)) {
            return "模型能力目录未声明支持此类附件。"
        }
        val model = provider.model.trim().lowercase(Locale.ROOT).substringAfterLast('/')
        val supported = when (provider.protocol) {
            Protocol.OPENAI -> when (kind) {
                MediaKind.IMAGE -> format.mime in CHAT_IMAGES && !model.contains("audio") &&
                    !OPENAI_TEXT_ONLY.containsMatchIn(model)
                MediaKind.AUDIO -> format.mime in CHAT_AUDIO && (capability != null || OPENAI_AUDIO.containsMatchIn(model))
                MediaKind.PDF -> (capability != null || model.startsWith("gpt-4o") || model.startsWith("gpt-4.1") ||
                    model.startsWith("gpt-5") || OPENAI_PDF_REASONING.containsMatchIn(model)) &&
                    !model.contains("audio") && !OPENAI_TEXT_ONLY.containsMatchIn(model)
                else -> false
            }
            Protocol.GEMINI -> !GEMINI_SPECIALIZED.containsMatchIn(model) &&
                (kind != MediaKind.IMAGE || format.mime in GEMINI_IMAGES)
            Protocol.ANTHROPIC -> when (kind) {
                MediaKind.IMAGE -> format.mime in CHAT_IMAGES && !ANTHROPIC_TEXT_ONLY.containsMatchIn(model)
                MediaKind.PDF -> !ANTHROPIC_TEXT_ONLY.containsMatchIn(model) &&
                    !model.startsWith("claude-3-opus") && !model.startsWith("claude-3-haiku")
                else -> false
            }
        }
        return when {
            !supported -> "所选协议或模型不支持此类附件。"
            capability == null && provider.modalities.none { it.equals(modality, ignoreCase = true) } ->
                "请确认此模型支持该类附件，并在模型设置中启用对应能力。"
            else -> null
        }
    }
}

private val OPENAI_TEXT_ONLY = Regex("^(?:gpt-3|gpt-4(?:$|-0|-0613|-0314|-32k)|o1-mini|o1-preview|o3-mini|babbage|davinci|text-|ft:|whisper|tts|dall-e|gpt-image)|realtime|search-preview|transcribe")
private val OPENAI_AUDIO = Regex("^(?:gpt-audio|gpt-4o(?:-mini)?-audio)(?:-|$)")
private val OPENAI_PDF_REASONING = Regex("^(?:o1|o3|o4-mini)(?:-|$)")
private val GEMINI_SPECIALIZED = Regex("embedding|imagen|(?:^|-)tts(?:-|$)|(?:^|-)live(?:-|$)|^veo")
private val ANTHROPIC_TEXT_ONLY = Regex("^claude-(?:1|2)(?:[.\\-]|$)|^claude-(?:instant|3-5-haiku)(?:-|$)")
private val CHAT_IMAGES = setOf("image/jpeg", "image/png", "image/gif", "image/webp")
private val CHAT_AUDIO = setOf("audio/wav", "audio/mpeg")
private val GEMINI_IMAGES = setOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif")
private val AUDIO_TYPES = setOf("audio/wav", "audio/mpeg", "audio/aiff", "audio/aac", "audio/ogg", "audio/flac")
private val VIDEO_TYPES = setOf("video/mp4", "video/mpeg", "video/quicktime", "video/x-msvideo",
    "video/x-flv", "video/webm", "video/x-ms-wmv", "video/3gpp")

private val EXTENSION_MIMES = mapOf(
    "txt" to "text/plain", "md" to "text/markdown", "csv" to "text/csv", "tsv" to "text/tab-separated-values",
    "log" to "text/plain", "rtf" to "application/rtf", "json" to "application/json", "xml" to "application/xml",
    "docx" to DOCX, "xlsx" to XLSX, "pptx" to PPTX, "pdf" to "application/pdf", "png" to "image/png",
    "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif", "webp" to "image/webp",
    "heic" to "image/heic", "heif" to "image/heif", "mp3" to "audio/mpeg", "wav" to "audio/wav",
    "aiff" to "audio/aiff", "aac" to "audio/aac", "ogg" to "audio/ogg", "flac" to "audio/flac",
    "mp4" to "video/mp4", "mpeg" to "video/mpeg", "mpg" to "video/mpeg", "mov" to "video/quicktime",
    "avi" to "video/x-msvideo", "flv" to "video/x-flv", "webm" to "video/webm", "wmv" to "video/x-ms-wmv",
    "3gp" to "video/3gpp"
)

private fun attachmentFormat(attachment: Attachment): MediaFormat? {
    val declared = attachment.mime.substringBefore(';').trim().lowercase(Locale.ROOT)
    val extensionMime = EXTENSION_MIMES[attachment.name.substringAfterLast('.', "").lowercase(Locale.ROOT)]
    val mime = when (declared) {
        "", "application/octet-stream", "application/zip", "application/x-zip-compressed" -> extensionMime ?: return null
        "audio/x-wav", "audio/wave", "audio/vnd.wave" -> "audio/wav"
        "audio/mp3", "audio/mpga" -> "audio/mpeg"
        "image/jpg" -> "image/jpeg"
        "video/avi" -> "video/x-msvideo"
        else -> declared
    }
    val kind = when (mime) {
        DOCX, XLSX, PPTX -> MediaKind.OFFICE
        "application/pdf" -> MediaKind.PDF
        in CHAT_IMAGES, in GEMINI_IMAGES -> MediaKind.IMAGE
        in AUDIO_TYPES -> MediaKind.AUDIO
        in VIDEO_TYPES -> MediaKind.VIDEO
        "application/json", "application/xml", "application/rtf" -> MediaKind.TEXT
        else -> if (mime.startsWith("text/")) MediaKind.TEXT else return null
    }
    return MediaFormat(kind, mime)
}

private fun plainText(bytes: ByteArray): String {
    val buffer = ByteBuffer.wrap(bytes)
    val charset = when {
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE
        else -> Charsets.UTF_8
    }
    val text = try {
        charset.newDecoder().decode(buffer).toString().removePrefix("\uFEFF")
    } catch (_: CharacterCodingException) {
        throw NetworkException("文本附件须使用 UTF-8 或带字节顺序标记的 UTF-16 编码。")
    }
    if ('\u0000' in text) throw NetworkException("附件不是可读取的纯文本。")
    return if (text.length <= MAX_EXTRACTED) text else text.take(MAX_EXTRACTED) + "\n[Attachment text truncated]"
}

private val SLIDE = Regex("ppt/slides/slide(\\d+)\\.xml")
private val SHEET = Regex("xl/worksheets/sheet(\\d+)\\.xml")
private const val SHARED_STRINGS = "xl/sharedStrings.xml"

private suspend fun officeText(mime: String, bytes: ByteArray): String {
    try {
        val entries = readOfficeEntries(mime, bytes)
        val shared = entries[SHARED_STRINGS]?.let { readSharedStrings(it) }.orEmpty()
        val text = StringBuilder()
        val documents = entries.filterKeys { it != SHARED_STRINGS }.entries.sortedBy { entry ->
            (SLIDE.matchEntire(entry.key) ?: SHEET.matchEntire(entry.key))?.groupValues?.get(1)?.toIntOrNull() ?: 0
        }
        for ((_, xml) in documents) {
            val parser = officeParser(xml)
            if (text.isNotEmpty()) text.append('\n')
            while (parser.eventType != XmlPullParser.END_DOCUMENT && text.length <= MAX_EXTRACTED) {
                currentCoroutineContext().ensureActive()
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> when {
                        mime == XLSX && parser.name == "c" -> {
                            val cell = readCell(parser, shared)
                            if (cell.isNotBlank()) text.append(cell).append('\t')
                        }
                        mime != XLSX && parser.name == "t" -> text.append(parser.nextText())
                    }
                    XmlPullParser.END_TAG -> if (parser.name == "p" || parser.name == "row") text.append('\n')
                }
                parser.next()
            }
            if (text.length > MAX_EXTRACTED) return text.substring(0, MAX_EXTRACTED) + "\n[Attachment text truncated]"
        }
        return text.toString().trim()
    } catch (error: IOException) {
        if (error is NetworkException) throw error
        throw NetworkException("办公文档损坏或无法读取。")
    } catch (_: XmlPullParserException) {
        throw NetworkException("办公文档损坏或无法读取。")
    }
}

private suspend fun readOfficeEntries(mime: String, bytes: ByteArray): Map<String, ByteArray> {
    val documents = mutableMapOf<String, ByteArray>()
    var inflated = 0L
    var count = 0
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        val buffer = ByteArray(8192)
        while (true) {
            currentCoroutineContext().ensureActive()
            val entry = zip.nextEntry ?: break
            if (++count > 2048) throw NetworkException("办公文档超过文本提取限制。")
            val retain = when (mime) {
                DOCX -> entry.name == "word/document.xml"
                PPTX -> SLIDE.matches(entry.name)
                XLSX -> SHEET.matches(entry.name) || entry.name == SHARED_STRINGS
                else -> false
            }
            val xml = if (retain && !entry.isDirectory) ByteArrayOutputStream() else null
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = zip.read(buffer)
                if (read == -1) break
                inflated += read
                if (inflated > 16 * MIB || (xml != null && xml.size() + read > 4 * MIB)) {
                    throw NetworkException("办公文档超过文本提取限制。")
                }
                xml?.write(buffer, 0, read)
            }
            if (xml != null) documents[entry.name] = xml.toByteArray()
        }
    }
    return documents
}

private fun officeParser(xml: ByteArray): XmlPullParser = Xml.newPullParser().apply {
    setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    setInput(ByteArrayInputStream(xml), null)
}

private suspend fun readSharedStrings(xml: ByteArray): List<String> {
    val parser = officeParser(xml)
    val values = mutableListOf<String>()
    val current = StringBuilder()
    while (parser.eventType != XmlPullParser.END_DOCUMENT) {
        currentCoroutineContext().ensureActive()
        if (parser.eventType == XmlPullParser.START_TAG && parser.name == "t") {
            current.append(parser.nextText())
        } else if (parser.eventType == XmlPullParser.END_TAG && parser.name == "si") {
            if (values.size >= 100_000) throw NetworkException("电子表格超过文本提取限制。")
            values.add(current.toString())
            current.setLength(0)
        }
        parser.next()
    }
    return values
}

private suspend fun readCell(parser: XmlPullParser, shared: List<String>): String {
    val depth = parser.depth
    val type = parser.getAttributeValue(null, "t")
    val content = StringBuilder()
    while (parser.next() != XmlPullParser.END_DOCUMENT) {
        currentCoroutineContext().ensureActive()
        if (parser.eventType == XmlPullParser.END_TAG && parser.depth == depth) break
        if (parser.eventType == XmlPullParser.START_TAG && (parser.name == "v" || parser.name == "t")) {
            content.append(parser.nextText())
        }
    }
    val value = content.toString()
    return if (type == "s") value.toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty() else value
}
