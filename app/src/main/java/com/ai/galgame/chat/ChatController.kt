package com.ai.galgame.chat

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

class ChatApp : Application() {
    val store: ChatStore by lazy { ChatStore(this) }
    val credentials: Credentials by lazy { Credentials(this) }
    val engine: ChatEngine by lazy { ChatEngine(store, credentials) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        ModelCatalog.load(this)
        scope.launch {
            store.state.map { it.settings.proactive && it.characters.any(Character::proactive) }
                .distinctUntilChanged().collect { Proactive.sync(this@ChatApp, store.state.value) }
        }
    }
}

class ChatController(application: Application) : AndroidViewModel(application) {
    private val app = application as ChatApp
    val store = app.store
    private val engine = app.engine
    val state = store.state
    val generation = engine.generation
    val notice = engine.notice
    private var request: Job? = null
    private var restoring = false

    fun report(message: String) = engine.report(message)
    fun clearNotice() = engine.report(null)

    fun stop() = engine.stop()

    fun send(conversationId: String, text: String, attachments: List<Attachment>): Boolean {
        val library = state.value
        val conversation = library.conversations.firstOrNull { it.id == conversationId } ?: return false
        val provider = library.providerFor(conversation)
        if (provider == null || app.credentials.get(Credentials.provider(provider)).isNullOrEmpty()) {
            report("请先在设置中配置当前会话的正文模型及 API Key。")
            return false
        }
        for (attachment in attachments) {
            val problem = AttachmentSupport.problem(provider, attachment)
            if (problem != null) { report("${attachment.name}：$problem"); return false }
        }
        if (attachments.size > 5 || attachments.sumOf { it.size } > MAX_TOTAL_MEDIA) {
            report("最多 5 个附件，合计不得超过 12 MiB。")
            return false
        }
        if (text.isBlank() && attachments.isEmpty()) return false
        return generate { engine.send(conversationId, text, attachments) }
    }

    fun sendMany(conversationId: String, texts: List<String>): Boolean {
        if (texts.isEmpty() || texts.size > 8 || texts.any(String::isBlank)) {
            report("一次最多发送 8 条非空消息。")
            return false
        }
        return generate { engine.sendMany(conversationId, texts) }
    }

    fun retryReply(conversationId: String, messageId: String) {
        val conversation = state.value.conversations.firstOrNull { it.id == conversationId } ?: return
        if (conversation.messages.lastOrNull()?.let { it.id == messageId && !it.proactive &&
                (it.state == MessageState.STOPPED || it.state == MessageState.FAILED) } == true) {
            generate { engine.retryReply(conversationId, messageId) }
        } else {
            report("可以从该回复的操作菜单创建重新生成分支。")
        }
    }

    fun retryOptions(conversationId: String, messageId: String) {
        generate { engine.retryOptions(conversationId, messageId) }
    }

    fun triggerProactive(conversationId: String): Boolean {
        val conversation = state.value.conversations.firstOrNull { it.id == conversationId } ?: return false
        if (state.value.providerFor(conversation) == null) {
            report("请先在设置中配置正文模型。")
            return false
        }
        return generate { engine.manualProactive(conversationId) }
    }

    fun editAndReply(conversationId: String, messageId: String, text: String): String? {
        if (busy()) return null
        return local {
            val branch = store.fork(conversationId, messageId, "编辑分支") { messages ->
                val latest = messages.last()
                require(latest.role == Role.USER && (text.isNotBlank() || latest.attachments.isNotEmpty())) { "请输入要发送的内容。" }
                messages.dropLast(1) + latest.copy(text = text.trim())
            }
            generate { engine.replay(branch) }
            branch
        }
    }

    fun regenerate(conversationId: String, messageId: String): String? {
        if (busy()) return null
        return local {
            val branch = store.fork(conversationId, messageId, "重新生成分支") { messages ->
                require(messages.last().role == Role.ASSISTANT && !messages.last().proactive) { "该消息无法重新生成。" }
                val prefix = messages.dropLast(1)
                require(prefix.any { it.role == Role.USER }) { "找不到要重新回复的用户消息。" }
                prefix
            }
            generate { engine.replay(branch) }
            branch
        }
    }

    fun saveCharacter(character: Character) { local { store.putCharacter(character) } }
    fun deleteCharacter(id: String) { local { store.deleteCharacter(id) } }

    fun deleteConversation(id: String, onDeleted: () -> Unit) {
        if (busy()) return
        request = viewModelScope.launch {
            attempt {
                engine.maintenance { store.deleteConversation(id) }
                onDeleted()
                report("会话已删除。")
            }
        }
    }

    fun saveProvider(provider: Provider, key: String) {
        local {
            val clean = provider.normalized()
            val reference = Credentials.provider(clean)
            val old = state.value.providers.firstOrNull { it.id == clean.id }
            require(key.isNotBlank() || old != null) { "请输入 API Key。" }
            app.credentials.put(reference, key)
            store.putProvider(clean)
            old?.let(Credentials::provider)?.takeUnless { it == reference }?.let(app.credentials::remove)
        }
    }

    fun deleteProvider(id: String) {
        local {
            val existing = state.value.providers.firstOrNull { it.id == id } ?: return@local
            store.deleteProvider(id)
            app.credentials.remove(Credentials.provider(existing))
        }
    }

    fun testProvider(provider: Provider, key: String, onResult: (String) -> Unit) {
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val clean = provider.normalized()
                    val value = key.trim().ifBlank { app.credentials.get(Credentials.provider(clean)).orEmpty() }
                    require(value.isNotBlank()) { "请填写此地址的 API Key。" }
                    val reply = Network.generate(clean, value, "请简短回复。", listOf(ModelTurn("user", "回复 OK。")))
                    require(reply.isNotBlank()) { "服务连接成功，但模型没有返回文本。" }
                }
                "测试成功，模型已返回文本。"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                friendlyError(failure)
            }
            onResult(result)
        }
    }

    fun listModels(provider: Provider, key: String, onResult: (List<RemoteModel>?, String?) -> Unit) {
        viewModelScope.launch {
            val result = try {
                val endpoint = safeEndpoint(provider.endpoint.ifBlank { provider.protocol.defaultEndpoint() })
                val clean = provider.copy(endpoint = endpoint)
                val value = key.trim().ifBlank { app.credentials.get(Credentials.provider(clean)).orEmpty() }
                require(value.isNotBlank()) { "请填写此服务的 API Key。" }
                Network.listModels(clean, value) to null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                null to friendlyError(failure)
            }
            onResult(result.first, result.second)
        }
    }

    fun saveSearch(config: SearchConfig, key: String) {
        local {
            val clean = config.copy(endpoint = safeEndpoint(config.endpoint.ifBlank { config.service.defaultEndpoint() }),
                extra = safeExtra(config.extra))
            val old = state.value.searches.firstOrNull { it.service == clean.service }
            require(key.isNotBlank() || old != null) { "请输入搜索 API Key。" }
            val reference = Credentials.search(clean)
            app.credentials.put(reference, key)
            store.putSearch(clean)
            old?.let(Credentials::search)?.takeUnless { it == reference }?.let(app.credentials::remove)
        }
    }

    fun deleteSearch(service: SearchService) {
        local {
            val old = state.value.searches.firstOrNull { it.service == service } ?: return@local
            store.deleteSearch(service)
            app.credentials.remove(Credentials.search(old))
        }
    }

    fun importAttachment(uri: Uri, onReady: (Attachment?) -> Unit) {
        viewModelScope.launch {
            onReady(attempt { withContext(Dispatchers.IO) { store.importAttachment(uri) } })
        }
    }

    fun exportBackup(uri: Uri) {
        viewModelScope.launch {
            attempt { withContext(Dispatchers.IO) { Backup.export(app, uri, store) }; report("备份已保存。") }
        }
    }

    fun importBackup(uri: Uri) {
        if (busy()) return
        restoring = true
        viewModelScope.launch {
            try {
                attempt {
                    engine.maintenance {
                        val old = state.value.references()
                        Backup.restore(app, uri, store)
                        (old - state.value.references()).forEach(app.credentials::remove)
                    }
                    report("备份已恢复。请在设置中检查模型和搜索 API Key。")
                }
            } finally {
                restoring = false
            }
        }
    }

    private fun Library.references() = providers.map(Credentials::provider).toSet() + searches.map(Credentials::search)

    private fun busy(): Boolean {
        if (!restoring && request?.isActive != true && generation.value == null) return false
        report("请等待当前任务完成，或先停止生成。")
        return true
    }

    private fun generate(action: suspend () -> Unit): Boolean {
        if (busy()) return false
        request = viewModelScope.launch { attempt { action() } }
        return true
    }

    private fun <T> local(action: () -> T): T? = try {
        check(!restoring) { "正在恢复备份，请稍后操作。" }
        action()
    } catch (failure: Exception) {
        report(friendlyError(failure))
        null
    }

    private suspend fun <T> attempt(action: suspend () -> T): T? = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        report(friendlyError(failure))
        null
    }
}

private fun Provider.normalized(): Provider {
    require(name.isNotBlank() && model.isNotBlank()) { "请填写配置名称和模型名称。" }
    return copy(name = name.trim(), model = model.trim(), endpoint = safeEndpoint(endpoint.ifBlank { protocol.defaultEndpoint() }),
        params = params.copy(extra = safeExtra(params.extra)))
}

internal fun safeEndpoint(value: String): String {
    val url = value.trim().toHttpUrlOrNull()
    require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
        url.fragment == null && url.query == null) { "服务地址必须是 HTTPS，且不能包含凭据、查询参数或片段。" }
    return url.toString().trimEnd('/')
}

internal fun isCredentialField(value: String): Boolean {
    val key = value.lowercase().filter(Char::isLetterOrDigit)
    return key in setOf("key", "auth", "authorization", "credential", "credentials", "password", "secret", "token", "clientsecret", "headers") ||
        key.endsWith("apikey") || key.endsWith("accesstoken") || key.endsWith("authtoken") || key.endsWith("bearertoken")
}

internal fun safeExtra(value: String): String {
    require(value.length <= 16000) { "额外 JSON 参数过长。" }
    val json = try { JSONObject(value.ifBlank { "{}" }) } catch (_: Exception) { error("额外参数必须是有效的 JSON 对象。") }
    fun validate(item: Any?, depth: Int) {
        require(depth <= 24) { "额外 JSON 参数嵌套过深。" }
        when (item) {
            is JSONObject -> for (name in item.keys()) {
                require(!isCredentialField(name)) { "请使用专用 API Key 字段保存凭据。" }
                validate(item.opt(name), depth + 1)
            }
            is JSONArray -> for (index in 0 until item.length()) validate(item.opt(index), depth + 1)
        }
    }
    validate(json, 0)
    return json.toString()
}
