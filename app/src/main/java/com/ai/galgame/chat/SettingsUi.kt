package com.ai.galgame.chat

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.json.JSONArray
import java.io.IOException
import java.io.StringReader

private val modalityLabels = linkedMapOf(
    "image" to "图片",
    "pdf" to "PDF 文档",
    "audio" to "音频",
    "video" to "视频",
)

private val Protocol.displayName: String
    get() = when (this) {
        Protocol.OPENAI -> "OpenAI"
        Protocol.GEMINI -> "Google Gemini"
        Protocol.ANTHROPIC -> "Anthropic Claude"
    }

private val SearchService.displayName: String
    get() = when (this) {
        SearchService.TAVILY -> "Tavily"
        SearchService.BRAVE -> "Brave Search"
        SearchService.EXA -> "Exa"
    }

private val Provider.choiceName: String get() = "$name · $model"

private const val BackupCoverage =
    "包含角色、人设、会话、消息、分支、记忆、消息引用的本地附件、服务配置和应用设置。API Key 不包含在备份中。"
private const val EndpointError = "请输入有效的 HTTPS 地址（不含凭据、查询参数或片段）。"
private val geminiModelId = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")

/** 设置的一级菜单项；每项进入后是一个只包含该组内容的二级页面。 */
internal enum class SettingsPage(val title: String, val summary: String) {
    Appearance("外观", "深色模式与动态取色"),
    Models("模型与 API", "默认模型与模型配置"),
    Search("联网搜索", "自动联网与搜索服务"),
    Proactive("主动消息与记忆", "主动消息、通知与记忆提取"),
    Backup("备份与恢复", "导出与恢复 ZIP 备份"),
    Privacy("隐私与凭据", "数据发送范围与密钥保护")
}

@Composable
internal fun SettingsScreen(
    library: Library,
    controller: ChatController,
    section: SettingsPage? = null,
    onSectionChange: (SettingsPage?) -> Unit = {},
    dynamicColor: Boolean = false,
    onDynamicColorChange: (Boolean) -> Unit = {},
    darkMode: DarkMode = DarkMode.System,
    onDarkModeChange: (DarkMode) -> Unit = {},
    oledBlack: Boolean = false,
    onOledBlackChange: (Boolean) -> Unit = {},
) {
    val settings = library.settings
    var showProviderEditor by rememberSaveable { mutableStateOf(false) }
    var editingProviderId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingSearchName by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingProviderId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingSearchName by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingRestore by rememberSaveable { mutableStateOf<Uri?>(null) }

    val createBackup = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) controller.exportBackup(uri)
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pendingRestore = uri
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (section == null) {
            SettingsPage.values().forEach { entry ->
                SettingsEntry(entry) { onSectionChange(entry) }
            }
        } else {
            SettingsCard(section.title) {
                when (section) {
                    SettingsPage.Appearance -> {
                        SettingsChoice(
                            label = "深色模式",
                            value = darkMode.label,
                            choices = DarkMode.values().map { it.label to it },
                            onSelect = onDarkModeChange,
                        )
                        SettingsSwitch(
                            label = "OLED 纯黑背景",
                            checked = oledBlack,
                            onChange = onOledBlackChange,
                        )
                        SettingsNote(
                            if (darkMode == DarkMode.Light) "当前为浅色模式，纯黑背景暂不生效；切到「跟随系统」或「深色」后背景与卡片将使用纯黑。"
                            else "深色模式下背景与卡片使用纯黑（像素不发光），适合 OLED 屏幕并更省电。卡片保留极暗的层次以便区分。"
                        )
                        SettingsSwitch(
                            label = "动态取色",
                            checked = dynamicColor && dynamicColorSupported,
                            enabled = dynamicColorSupported,
                            onChange = onDynamicColorChange,
                        )
                        SettingsNote(
                            if (dynamicColorSupported) "开启后界面配色跟随系统壁纸的主题色；关闭则使用应用内置配色。更换壁纸后重新打开应用即可更新。"
                            else "动态取色需要 Android 12 及以上系统，当前系统将使用应用内置配色。"
                        )
                    }

                    SettingsPage.Models -> {
                        SettingsNote("使用你自己的 API Key。聊天内容由本机直接发送到所选模型服务。")
                        val providers = library.providers
                        val providerChoices = providers.map { it.choiceName to it.id }
                        SettingsChoice(
                            label = "默认正文模型",
                            value = providers.firstOrNull { it.id == settings.defaultProviderId }?.choiceName
                                ?: "自动选择",
                            choices = listOf("自动选择" to null) + providerChoices,
                            onSelect = { id -> controller.store.updateSettings { it.copy(defaultProviderId = id) } },
                        )
                        SettingsChoice(
                            label = "默认选项模型",
                            value = providers.firstOrNull { it.id == settings.optionsProviderId }?.choiceName
                                ?: "跟随正文模型",
                            choices = listOf("跟随正文模型" to null) + providerChoices,
                            onSelect = { id -> controller.store.updateSettings { it.copy(optionsProviderId = id) } },
                        )
                        if (providers.isEmpty()) SettingsNote("尚无模型配置。添加配置后即可选用。")
                        for (provider in providers) {
                            HorizontalDivider()
                            Text(provider.name, style = MaterialTheme.typography.titleSmall)
                            SettingsNote("${provider.protocol.displayName} · ${provider.model}")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    editingProviderId = provider.id
                                    showProviderEditor = true
                                }) { Text("编辑 / 测试") }
                                TextButton(onClick = { deletingProviderId = provider.id }) { Text("删除") }
                            }
                        }
                        Button(onClick = {
                            editingProviderId = null
                            showProviderEditor = true
                        }) { Text("添加模型配置") }
                    }

                    SettingsPage.Search -> {
                        SettingsSwitch("允许自动联网搜索", settings.searchEnabled) { enabled ->
                            controller.store.updateSettings { it.copy(searchEnabled = enabled) }
                        }
                        val enabledServices = SearchService.values().filter { service ->
                            library.searches.any { it.service == service && it.enabled }
                        }
                        if (settings.searchEnabled && enabledServices.isEmpty()) {
                            SettingsNote("请先配置并启用至少一个搜索服务。")
                        }
                        SettingsChoice(
                            label = "首选搜索服务",
                            value = settings.preferredSearch?.let {
                                if (it in enabledServices) it.displayName else "${it.displayName}（已停用，将自动选择）"
                            } ?: "自动选择",
                            choices = listOf("自动选择" to null) + enabledServices.map { it.displayName to it },
                            onSelect = { service -> controller.store.updateSettings { it.copy(preferredSearch = service) } },
                        )
                        for (service in SearchService.values()) {
                            val config = library.searches.firstOrNull { it.service == service }
                            HorizontalDivider()
                            Text(service.displayName, style = MaterialTheme.typography.titleSmall)
                            SettingsNote(when (config?.enabled) {
                                true -> "已启用"
                                false -> "已停用"
                                null -> "未配置"
                            })
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { editingSearchName = service.name }) {
                                    Text(if (config == null) "配置" else "编辑")
                                }
                                if (config != null) {
                                    TextButton(onClick = { deletingSearchName = service.name }) { Text("删除") }
                                }
                            }
                        }
                    }

                    SettingsPage.Proactive -> {
                        SettingsSwitch("允许主动消息", settings.proactive) { enabled ->
                            controller.store.updateSettings { it.copy(proactive = enabled) }
                        }
                        SettingsNote("角色仍可单独开启或关闭主动消息。发送时间受系统后台限制和网络状态影响。")
                        if (settings.proactive) NotificationSettings()
                        HorizontalDivider()
                        SettingsSwitch("自动提取角色记忆", settings.extractMemories) { enabled ->
                            controller.store.updateSettings { it.copy(extractMemories = enabled) }
                        }
                    }

                    SettingsPage.Backup -> {
                        SettingsNote(BackupCoverage)
                        SettingsNote("备份文件未加密。若选择云端位置，文件将由该存储服务保管。")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                try {
                                    createBackup.launch("ai-chat-backup.zip")
                                } catch (_: ActivityNotFoundException) {
                                    controller.report("无法打开系统文件选择器。")
                                }
                            }) { Text("导出备份") }
                            OutlinedButton(onClick = {
                                try {
                                    openBackup.launch(arrayOf("*/*"))
                                } catch (_: ActivityNotFoundException) {
                                    controller.report("无法打开系统文件选择器。")
                                }
                            }) { Text("恢复备份") }
                        }
                    }

                    SettingsPage.Privacy -> {
                        SettingsNote("聊天正文、相关历史、记忆和附件会按功能需要发送给你配置的模型服务。联网搜索时，搜索查询将发送给所选搜索服务，结果也可能作为上下文发送给模型。")
                        SettingsNote("API Key 由设备的安全凭据存储保护。请将密钥填在 API Key 栏，勿填入服务地址或额外 JSON。聊天记录等普通本地数据未额外加密。")
                    }
                }
            }
        }
    }

    if (showProviderEditor) {
        val provider = library.providers.firstOrNull { it.id == editingProviderId }
        if (editingProviderId == null || provider != null) {
            ProviderEditor(provider, controller, onDismiss = { showProviderEditor = false })
        }
    }
    editingSearchName?.let { name ->
        val service = SearchService.valueOf(name)
        SearchEditor(service, library.searches.firstOrNull { it.service == service }, controller) {
            editingSearchName = null
        }
    }
    deletingProviderId?.let { id ->
        library.providers.firstOrNull { it.id == id }?.let { provider ->
            SettingsConfirmation(
                title = "删除模型配置？",
                message = "将删除「${provider.name}」及其 API Key。使用此配置的会话可能需要重新选择模型。",
                action = "删除",
                onDismiss = { deletingProviderId = null },
                onConfirm = { controller.deleteProvider(id) },
            )
        }
    }
    deletingSearchName?.let { name ->
        val service = SearchService.valueOf(name)
        SettingsConfirmation(
            title = "删除搜索配置？",
            message = "将删除 ${service.displayName} 的配置及其 API Key。",
            action = "删除",
            onDismiss = { deletingSearchName = null },
            onConfirm = { controller.deleteSearch(service) },
        )
    }
    pendingRestore?.let { uri ->
        SettingsConfirmation(
            title = "覆盖当前数据？",
            message = "$BackupCoverage\n\n恢复会用备份中的数据替换当前资料库和设置，不会合并。仅匹配的本机配置可保留原密钥，其他密钥需重新填写。",
            action = "确认覆盖",
            onDismiss = { pendingRestore = null },
            onConfirm = { controller.importBackup(uri) },
        )
    }
}

@Composable
private fun ProviderEditor(original: Provider?, controller: ChatController, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val capabilities = remember { ModelCatalog.load(context) }
    var protocol by remember { mutableStateOf(original?.protocol ?: Protocol.OPENAI) }
    var name by remember { mutableStateOf(original?.name.orEmpty()) }
    var endpoint by remember { mutableStateOf(original?.endpoint ?: protocol.defaultEndpoint()) }
    var model by remember { mutableStateOf(original?.model.orEmpty()) }
    var manualModalities by remember { mutableStateOf(original?.modalities ?: setOf("image")) }
    var remoteModels by remember { mutableStateOf<List<RemoteModel>>(emptyList()) }
    var modelsLoading by remember { mutableStateOf(false) }
    var modelListError by remember { mutableStateOf<String?>(null) }
    var showModelPicker by remember { mutableStateOf(false) }
    var apiKey by remember { mutableStateOf("") }
    var temperature by remember { mutableStateOf(original?.params?.temperature?.toString().orEmpty()) }
    var topP by remember { mutableStateOf(original?.params?.topP?.toString().orEmpty()) }
    var maxTokens by remember { mutableStateOf(original?.params?.maxTokens?.toString().orEmpty()) }
    var frequencyPenalty by remember { mutableStateOf(original?.params?.frequencyPenalty?.toString().orEmpty()) }
    var presencePenalty by remember { mutableStateOf(original?.params?.presencePenalty?.toString().orEmpty()) }
    var stop by remember { mutableStateOf(original?.params?.stop?.takeIf { it.isNotEmpty() }?.let { JSONArray(it).toString() }.orEmpty()) }
    var seed by remember { mutableStateOf(original?.params?.seed?.toString().orEmpty()) }
    var extra by remember { mutableStateOf(original?.params?.extra ?: "{}") }
    var contextLimit by remember { mutableStateOf(original?.contextLimit?.toString() ?: "32000") }
    var reasoningEffort by remember { mutableStateOf(original?.reasoningEffort) }
    val newProviderId = remember { original?.id ?: newId() }
    var validate by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }

    val contextTokens = contextLimit.trim().toIntOrNull()?.takeIf { it > 0 }
    val outputTokens = maxTokens.trim().toIntOrNull()?.takeIf { it > 0 }
    val parsedSeed = seed.trim().toIntOrNull()
    val temperatureMax = if (protocol == Protocol.ANTHROPIC) 1.0 else 2.0
    val parsedTemperature = temperature.trim().toDoubleOrNull()?.takeIf { it in 0.0..temperatureMax }
    val parsedTopP = topP.trim().toDoubleOrNull()?.takeIf { it in 0.0..1.0 }
    val parsedFrequency = frequencyPenalty.trim().toDoubleOrNull()?.takeIf { it in -2.0..2.0 }
    val parsedPresence = presencePenalty.trim().toDoubleOrNull()?.takeIf { it in -2.0..2.0 }
    val json = extra.trim().ifEmpty { "{}" }
    val extraError = remember(json) { extraJsonError(json) }
    val stopSequences = remember(stop) { parseStopSequences(stop) }
    val nameError = "请输入配置名称。".takeIf { name.isBlank() }
    val modelError = when {
        model.isBlank() -> "请输入模型名称。"
        protocol == Protocol.GEMINI && !geminiModelId.matches(model.trim().removePrefix("models/")) -> "请输入有效的 Gemini 模型 ID。"
        else -> null
    }
    val validatedEndpoint = checkedEndpoint(endpoint)
    val endpointError = EndpointError.takeIf { validatedEndpoint == null }
    val credentialScopeChanged = original != null && (original.protocol != protocol ||
        (validatedEndpoint != null && validatedEndpoint != checkedEndpoint(original.endpoint.ifBlank { original.protocol.defaultEndpoint() })))
    val keyError = apiKeyError(apiKey, original != null, credentialScopeChanged)
    val matchedCapability = ModelCatalog.find(capabilities, model)
    val efforts = matchedCapability?.selectableEfforts.orEmpty()
    val effectiveModalities = matchedCapability?.let(ModelCatalog::attachmentModalities) ?: manualModalities
    val contextError = "上下文限制必须是正整数。".takeIf { contextTokens == null }
    val temperatureError = "请输入 0 到 $temperatureMax 之间的数字。"
        .takeIf { temperature.isNotBlank() && parsedTemperature == null }
    val topPError = "请输入 0 到 1 之间的数字。".takeIf { topP.isNotBlank() && parsedTopP == null }
    val maxTokensError = "最大输出令牌数必须是正整数。".takeIf { maxTokens.isNotBlank() && outputTokens == null }
    val frequencyError = "请输入 -2 到 2 之间的数字。".takeIf { frequencyPenalty.isNotBlank() && parsedFrequency == null }
    val presenceError = "请输入 -2 到 2 之间的数字。".takeIf { presencePenalty.isNotBlank() && parsedPresence == null }
    val seedError = "随机种子必须是 32 位整数。".takeIf { seed.isNotBlank() && parsedSeed == null }
    val stopError = "请输入由非空字符串组成的 JSON 数组。".takeIf { stopSequences == null }
    val firstError = listOfNotNull(
        nameError, endpointError, modelError, keyError, contextError, temperatureError,
        topPError, maxTokensError, frequencyError, presenceError, stopError, seedError, extraError,
    ).firstOrNull()

    fun validatedProvider(): Provider? {
        validate = true
        if (firstError != null || validatedEndpoint == null || contextTokens == null || stopSequences == null) return null
        return Provider(
            id = newProviderId,
            name = name.trim(),
            protocol = protocol,
            endpoint = validatedEndpoint,
            model = model.trim(),
            params = ModelParams(
                temperature = parsedTemperature,
                topP = parsedTopP,
                maxTokens = outputTokens,
                frequencyPenalty = parsedFrequency,
                presencePenalty = parsedPresence,
                stop = stopSequences,
                seed = parsedSeed,
                extra = json,
            ),
            modalities = effectiveModalities,
            contextLimit = contextTokens,
            reasoningEffort = reasoningEffort?.takeIf { it in efforts },
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (original == null) "添加模型配置" else "编辑模型配置") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(
                    modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SettingsField("配置名称", name, { name = it }, error = nameError.takeIf { validate })
                    SettingsChoice("API 协议", protocol.displayName, Protocol.values().map { it.displayName to it }, enabled = !modelsLoading) {
                        if (endpoint.isBlank() || endpoint.trim() == protocol.defaultEndpoint()) {
                            endpoint = it.defaultEndpoint()
                        }
                        protocol = it
                        remoteModels = emptyList()
                        modelListError = null
                    }
                    SettingsField("API 地址 / Base URL", endpoint, {
                        endpoint = it
                        remoteModels = emptyList()
                        modelListError = null
                    }, error = endpointError.takeIf { validate }, keyboardType = KeyboardType.Uri, enabled = !modelsLoading)
                    TextButton(enabled = !modelsLoading, onClick = {
                        endpoint = protocol.defaultEndpoint()
                        remoteModels = emptyList()
                        modelListError = null
                    }) { Text("使用协议默认地址") }
                    KeyField(apiKey, {
                        apiKey = it
                        remoteModels = emptyList()
                        modelListError = null
                    }, original != null, credentialScopeChanged, keyError.takeIf { validate }, enabled = !modelsLoading)
                    SettingsField("模型 ID", model, {
                        if (it != model) reasoningEffort = null
                        model = it
                    }, error = modelError.takeIf { validate })
                    OutlinedButton(enabled = !modelsLoading, onClick = {
                        if (validatedEndpoint == null || keyError != null) {
                            modelListError = endpointError ?: keyError
                            return@OutlinedButton
                        }
                        modelsLoading = true
                        modelListError = null
                        val draftProvider = Provider(id = newProviderId, name = name, protocol = protocol,
                            endpoint = validatedEndpoint, model = model)
                        controller.listModels(draftProvider, apiKey) { choices, error ->
                            modelsLoading = false
                            remoteModels = choices.orEmpty()
                            modelListError = error ?: if (choices.isNullOrEmpty()) "此账户未返回可用模型，请手动填写模型 ID。" else null
                            showModelPicker = remoteModels.isNotEmpty()
                        }
                    }) { Text(if (modelsLoading) "正在获取…" else "联网获取模型列表") }
                    if (remoteModels.isNotEmpty() && !modelsLoading) {
                        TextButton(onClick = { showModelPicker = true }) { Text("选择模型 (${remoteModels.size})") }
                    }
                    modelListError?.let { SettingsNote(it) }
                    matchedCapability?.let { capability ->
                        SettingsNote("目录：${capability.displayName} · 输入 ${capability.inputModalities.joinToString()} · 输出 ${capability.outputModalities.joinToString()}")
                    } ?: if (model.isNotBlank()) SettingsNote("能力目录中没有此模型的记录；保留手动附件能力，不会发送目录推理参数。") else Unit
                    if (efforts.isNotEmpty()) {
                        val default = matchedCapability?.defaultEffort?.let { "默认（${effortLabel(it)}）" } ?: "服务默认"
                        SettingsChoice("推理强度", reasoningEffort?.takeIf { it in efforts }?.let(::effortLabel) ?: default,
                            listOf(default to null) + efforts.map { effortLabel(it) to it }) {
                            reasoningEffort = it
                        }
                    } else {
                        val reason = when {
                            model.isBlank() -> "请先选择模型"
                            matchedCapability == null -> "模型能力未知"
                            else -> "此模型不可调整"
                        }
                        SettingsChoice<String?>("推理强度", reason, emptyList(), enabled = false) {}
                    }
                    SettingsField("上下文限制（令牌）", contextLimit, { contextLimit = it },
                        error = contextError.takeIf { validate }, keyboardType = KeyboardType.Number)

                    Text("附件能力", style = MaterialTheme.typography.titleSmall)
                    SettingsNote(if (matchedCapability == null) "按模型文档声明支持的类型。实际可用性仍受模型和 API 协议限制。"
                        else "附件能力已根据随应用提供的模型目录自动读取。")
                    for ((type, label) in modalityLabels) {
                        val checked = type in effectiveModalities
                        Row(
                            modifier = Modifier.fillMaxWidth().toggleable(
                                value = checked,
                                enabled = matchedCapability == null,
                                role = Role.Checkbox,
                                onValueChange = {
                                    if (matchedCapability == null) {
                                        manualModalities = if (it) manualModalities + type else manualModalities - type
                                    }
                                },
                            ).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Checkbox(checked, enabled = matchedCapability == null, onCheckedChange = null)
                            Text(label)
                        }
                    }

                    Text("生成参数", style = MaterialTheme.typography.titleSmall)
                    SettingsNote("参数可留空。请按服务和模型支持的范围填写。")
                    SettingsField("温度（Temperature）", temperature, { temperature = it },
                        error = temperatureError.takeIf { validate }, keyboardType = KeyboardType.Decimal)
                    SettingsField("核采样（Top P）", topP, { topP = it },
                        error = topPError.takeIf { validate }, keyboardType = KeyboardType.Decimal)
                    SettingsField("最大输出令牌数（Max Tokens）", maxTokens, { maxTokens = it },
                        error = maxTokensError.takeIf { validate }, keyboardType = KeyboardType.Number)
                    SettingsField("频率惩罚（Frequency Penalty）", frequencyPenalty, { frequencyPenalty = it },
                        error = frequencyError.takeIf { validate })
                    SettingsField("存在惩罚（Presence Penalty）", presencePenalty, { presencePenalty = it },
                        error = presenceError.takeIf { validate })
                    SettingsField("停止序列（Stop Sequences）", stop, { stop = it },
                        error = stopError.takeIf { validate }, help = "JSON 字符串数组，例如 [\"###\", \"\\n\"]。", lines = 2)
                    SettingsField("随机种子（Seed）", seed, { seed = it }, error = seedError.takeIf { validate })
                    SettingsField("额外模型参数（JSON）", extra, { extra = it },
                        error = extraError.takeIf { validate }, help = "JSON 对象，留空视为 {}。请勿填写密钥。", lines = 3)
                }
                if (validate && firstError != null) {
                    Text(firstError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (testing) SettingsNote("正在测试模型连接…")
                testResult?.let { SettingsNote("最近一次测试：$it") }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss) { Text("取消") }
                TextButton(
                    enabled = !testing,
                    onClick = {
                        validatedProvider()?.let { provider ->
                            val submittedKey = apiKey.trim()
                            testResult = null
                            testing = true
                            controller.testProvider(provider, submittedKey) { result ->
                                testing = false
                                testResult = (if (submittedKey.isEmpty()) result else result.replace(submittedKey, "••••"))
                                    .take(240)
                            }
                        }
                    },
                ) { Text("测试连接") }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !testing,
                onClick = {
                    validatedProvider()?.let { provider ->
                        controller.saveProvider(provider, apiKey.trim())
                        onDismiss()
                    }
                },
            ) { Text("保存") }
        },
    )
    if (showModelPicker) {
        var filter by remember { mutableStateOf("") }
        val visible = remember(filter, remoteModels) {
            val query = filter.trim()
            remoteModels.filter { it.id.contains(query, true) || it.displayName.contains(query, true) }
        }
        AlertDialog(onDismissRequest = { showModelPicker = false }, title = { Text("选择在线模型") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsField("搜索模型", filter, { filter = it })
                if (visible.isEmpty()) SettingsNote("没有匹配的模型。")
                LazyColumn(Modifier.fillMaxWidth().height(280.dp)) {
                    items(visible, key = { it.id }) { item ->
                        DropdownMenuItem(text = {
                            Column {
                                Text(item.displayName)
                                if (item.id != item.displayName) SettingsNote(item.id)
                            }
                        }, onClick = {
                            if (item.id != model) reasoningEffort = null
                            model = item.id
                            if (name.isBlank()) name = item.displayName
                            showModelPicker = false
                        })
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { showModelPicker = false }) { Text("关闭") } })
    }
}

private fun effortLabel(effort: String) = when (effort) {
    "none" -> "关闭"
    "enabled" -> "开启"
    else -> effort
}

@Composable
private fun SearchEditor(
    service: SearchService,
    original: SearchConfig?,
    controller: ChatController,
    onDismiss: () -> Unit,
) {
    var endpoint by remember { mutableStateOf(original?.endpoint ?: service.defaultEndpoint()) }
    var apiKey by remember { mutableStateOf("") }
    var extra by remember { mutableStateOf(original?.extra ?: "{}") }
    var enabled by remember { mutableStateOf(original?.enabled ?: true) }
    var validate by remember { mutableStateOf(false) }
    val json = extra.trim().ifEmpty { "{}" }
    val extraError = remember(json) { extraJsonError(json) }
    val validatedEndpoint = checkedEndpoint(endpoint)
    val endpointError = EndpointError.takeIf { validatedEndpoint == null }
    val credentialScopeChanged = original != null && validatedEndpoint != null &&
        validatedEndpoint != checkedEndpoint(original.endpoint.ifBlank { service.defaultEndpoint() })
    val keyError = apiKeyError(apiKey, original != null, credentialScopeChanged)
    val firstError = endpointError ?: keyError ?: extraError

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("配置 ${service.displayName}") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SettingsSwitch("启用此服务", enabled) { enabled = it }
                    SettingsField("搜索服务地址", endpoint, { endpoint = it },
                        error = endpointError.takeIf { validate }, keyboardType = KeyboardType.Uri)
                    TextButton(onClick = { endpoint = service.defaultEndpoint() }) { Text("使用默认地址") }
                    KeyField(apiKey, { apiKey = it }, original != null, credentialScopeChanged, keyError.takeIf { validate })
                    SettingsField("额外搜索参数（JSON）", extra, { extra = it },
                        error = extraError.takeIf { validate }, help = "JSON 对象，留空视为 {}。请勿填写密钥。", lines = 3)
                }
                if (validate && firstError != null) {
                    Text(firstError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        confirmButton = {
            TextButton(onClick = {
                validate = true
                if (firstError == null && validatedEndpoint != null) {
                    controller.saveSearch(SearchConfig(service, validatedEndpoint, json, enabled), apiKey.trim())
                    onDismiss()
                }
            }) { Text("保存") }
        },
    )
}

@Composable
private fun NotificationSettings() {
    val context = LocalContext.current
    val manager = remember(context) { NotificationManagerCompat.from(context) }
    var notificationsEnabled by remember { mutableStateOf(manager.areNotificationsEnabled()) }
    var permissionRequested by rememberSaveable { mutableStateOf(false) }
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsEnabled = granted && manager.areNotificationsEnabled()
    }
    val openNotificationSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        notificationsEnabled = manager.areNotificationsEnabled()
    }
    if (!notificationsEnabled) {
        SettingsNote("系统通知未开启。开启通知后，可在应用外接收主动消息提醒。")
        TextButton(onClick = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !permissionRequested &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                permissionRequested = true
                requestPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                try {
                    openNotificationSettings.launch(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName)
                    })
                } catch (_: ActivityNotFoundException) {
                    openNotificationSettings.launch(Intent(
                        AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    ))
                }
            }
        }) { Text("开启系统通知") }
    }
}

@Composable
private fun SettingsEntry(page: SettingsPage, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.72f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(page.title, style = MaterialTheme.typography.titleMedium)
                Text(page.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 4.dp))
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.72f),
            contentColor = MaterialTheme.colorScheme.onSurface
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsNote(message: String) {
    Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SettingsSwitch(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}

@Composable
private fun <T> SettingsChoice(label: String, value: String, choices: List<Pair<String, T>>, enabled: Boolean = true, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Box {
            OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = enabled, onClick = { expanded = true }) { Text(value) }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                for ((name, option) in choices) {
                    DropdownMenuItem(text = { Text(name) }, onClick = {
                        expanded = false
                        onSelect(option)
                    })
                }
            }
        }
    }
}

@Composable
private fun SettingsField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    error: String? = null,
    help: String? = null,
    lines: Int = 1,
    keyboardType: KeyboardType = KeyboardType.Text,
    enabled: Boolean = true,
) {
    val message = error ?: help
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = lines == 1,
        minLines = lines,
        maxLines = if (lines == 1) 1 else 6,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, autoCorrectEnabled = false),
        isError = error != null,
        enabled = enabled,
        supportingText = if (message != null) ({ Text(message) }) else null,
    )
}

@Composable
private fun KeyField(value: String, onChange: (String) -> Unit, existing: Boolean, scopeChanged: Boolean, error: String?, enabled: Boolean = true) {
    val message = error ?: when {
        scopeChanged -> "协议或服务地址已更改，请重新输入密钥。"
        existing -> "留空保留已保存的密钥。"
        else -> null
    }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text("API Key") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        isError = error != null,
        enabled = enabled,
        supportingText = if (message != null) ({ Text(message) }) else null,
    )
}

@Composable
private fun SettingsConfirmation(title: String, message: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message, modifier = Modifier.verticalScroll(rememberScrollState())) },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(action, color = MaterialTheme.colorScheme.error) }
        },
    )
}

private fun checkedEndpoint(address: String): String? = try {
    safeEndpoint(address)
} catch (_: IllegalArgumentException) {
    null
}

private fun apiKeyError(key: String, existing: Boolean, scopeChanged: Boolean): String? {
    val trimmed = key.trim()
    return when {
        trimmed.isEmpty() && scopeChanged -> "协议或服务地址已更改，请重新输入密钥。"
        trimmed.isEmpty() && !existing -> "请输入 API Key。"
        trimmed.any { it !in '!'..'~' } -> "API Key 不能包含空格或无效字符。"
        else -> null
    }
}

private fun extraJsonError(json: String): String? {
    if (json.length > 16_000) return "额外 JSON 参数过长。"
    if (!isJsonObject(json)) return "请输入有效的 JSON 对象。"
    return try {
        safeExtra(json)
        null
    } catch (error: IllegalArgumentException) {
        error.message ?: "额外 JSON 参数无效。"
    } catch (_: IllegalStateException) {
        "请输入有效的 JSON 对象。"
    }
}

private fun isJsonObject(json: String): Boolean = try {
    JsonReader(StringReader(json)).use { reader ->
        reader.strictness = Strictness.STRICT
        if (reader.peek() != JsonToken.BEGIN_OBJECT) return@use false
        reader.skipValue()
        reader.peek() == JsonToken.END_DOCUMENT
    }
} catch (_: IOException) {
    false
}

private fun parseStopSequences(json: String): List<String>? {
    if (json.isBlank()) return emptyList()
    return try {
        JsonReader(StringReader(json)).use { reader ->
            reader.strictness = Strictness.STRICT
            if (reader.peek() != JsonToken.BEGIN_ARRAY) return null
            reader.beginArray()
            val sequences = mutableListOf<String>()
            while (reader.hasNext()) {
                if (reader.peek() != JsonToken.STRING) return null
                val sequence = reader.nextString()
                if (sequence.isEmpty()) return null
                sequences.add(sequence)
            }
            reader.endArray()
            sequences.takeIf { reader.peek() == JsonToken.END_DOCUMENT }
        }
    } catch (_: IOException) {
        null
    }
}
