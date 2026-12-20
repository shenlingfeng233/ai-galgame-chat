package com.ai.galgame.chat

import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import java.net.URI
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal fun formatReasoningDuration(durationMs: Long?): String = durationMs?.let {
    "${String.format(Locale.ROOT, "%.1f", it.coerceAtLeast(0) / 1000.0)}s"
} ?: "计时中"

internal class AttachmentDrafts(private val savedState: SavedStateHandle) : ViewModel() {
    val drafts = savedState.getStateFlow("attachmentDrafts", Bundle())
    private val pending = mutableStateMapOf<String, Int>()

    fun importCount(id: String): Int = pending[id] ?: 0

    fun startImport(id: String, count: Int) {
        pending[id] = importCount(id) + count
    }

    fun finishImport(id: String, attachment: Attachment?) {
        val remaining = pending[id] ?: return
        if (remaining > 1) pending[id] = remaining - 1 else pending.remove(id)
        if (attachment != null) replace(id, drafts.value.attachmentsFor(id) + attachment)
    }

    fun clear(id: String) {
        pending.remove(id)
        replace(id, emptyList())
    }

    fun replace(id: String, attachments: List<Attachment>) {
        savedState["attachmentDrafts"] = Bundle(drafts.value).apply {
            if (attachments.isEmpty()) remove(id)
            else putParcelableArrayList(id, ArrayList(attachments.map { attachment ->
                Bundle().apply {
                    putString("id", attachment.id)
                    putString("name", attachment.name)
                    putString("mime", attachment.mime)
                    putLong("size", attachment.size)
                }
            }))
        }
    }
}

@Suppress("DEPRECATION")
private fun Bundle.attachmentsFor(id: String): List<Attachment> =
    getParcelableArrayList<Bundle>(id).orEmpty().mapNotNull { item ->
        Attachment(item.getString("id") ?: return@mapNotNull null, item.getString("name").orEmpty(),
            item.getString("mime").orEmpty(), item.getLong("size"))
    }

@Composable
internal fun ConversationScreen(
    library: Library,
    conversation: Conversation,
    character: Character?,
    generation: Generation?,
    controller: ChatController,
    attachmentDrafts: AttachmentDrafts,
    topPadding: Dp,
    onNavigate: (String) -> Unit,
    onSettings: () -> Unit,
    onDetails: () -> Unit
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val atLatest by remember { derivedStateOf { !listState.canScrollBackward } }
    var draft by rememberSaveable { mutableStateOf("") }
    var batchMode by rememberSaveable { mutableStateOf(false) }
    var batchDrafts by rememberSaveable { mutableStateOf(listOf<String>()) }
    val allAttachments by attachmentDrafts.drafts.collectAsStateWithLifecycle()
    val attachments = remember(allAttachments, conversation.id) { allAttachments.attachmentsFor(conversation.id) }
    val imports = attachmentDrafts.importCount(conversation.id)
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var regenerateId by rememberSaveable { mutableStateOf<String?>(null) }
    var sourcesId by rememberSaveable { mutableStateOf<String?>(null) }
    var attachMenu by remember { mutableStateOf(false) }
    var followNextMessage by remember { mutableStateOf(false) }
    var originalCount by remember { mutableStateOf(0) }
    val currentGeneration = generation?.takeIf { it.conversationId == conversation.id }
    val provider = library.providerFor(conversation)
    val optionsProvider = library.optionsFor(conversation)
    val attachmentIssues = remember(provider, attachments) {
        attachments.associate { attachment ->
            attachment.id to if (provider == null) null else AttachmentSupport.problem(provider, attachment)
        }
    }
    val busy = generation != null
    val canSendText = !busy && provider != null && character != null
    val overSize = attachments.sumOf { it.size } > MAX_TOTAL_MEDIA
    val canSendDraft = canSendText && imports == 0 && !overSize && attachmentIssues.values.none { it != null }
    fun importPicked(files: List<Uri>) {
        val slots = (5 - attachmentDrafts.drafts.value.attachmentsFor(conversation.id).size -
            attachmentDrafts.importCount(conversation.id)).coerceAtLeast(0)
        val chosen = files.take(slots)
        if (chosen.size < files.size) controller.report("最多添加 5 个附件，超出的文件未导入。")
        if (chosen.isNotEmpty()) attachmentDrafts.startImport(conversation.id, chosen.size)
        chosen.forEach { uri ->
            controller.importAttachment(uri) { attachment -> attachmentDrafts.finishImport(conversation.id, attachment) }
        }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(5)) {
        importPicked(it)
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(5)) {
        importPicked(it)
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        importPicked(it)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        importPicked(it)
    }

    fun submit(text: String, fromDraft: Boolean) {
        val files = if (fromDraft) attachments else emptyList()
        if (!(if (fromDraft) canSendDraft else canSendText) || (text.isBlank() && files.isEmpty())) return
        if (!controller.send(conversation.id, text.trim(), files)) return
        focus.clearFocus()
        followNextMessage = true
        originalCount = conversation.messages.size
        if (fromDraft) {
            draft = ""
            attachmentDrafts.clear(conversation.id)
        }
    }

    fun submitBatch() {
        val messages = (batchDrafts + draft).map(String::trim).filter(String::isNotBlank)
        if (messages.size < 2 || !canSendText) return
        if (!controller.sendMany(conversation.id, messages)) return
        focus.clearFocus()
        batchMode = false
        batchDrafts = emptyList()
        draft = ""
        followNextMessage = true
        originalCount = conversation.messages.size
    }

    fun triggerProactive() {
        if (!canSendText) return
        if (controller.triggerProactive(conversation.id)) {
            followNextMessage = true
            originalCount = conversation.messages.size
        }
    }

    LaunchedEffect(conversation.messages.size) {
        if (followNextMessage && conversation.messages.size > originalCount) {
            listState.scrollToItem(0)
            followNextMessage = false
        }
    }

    var bottomHeightPx by remember { mutableStateOf(0) }
    var modelRowHeightPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val backdrop = rememberBackdrop()
    val bottomInset = with(density) { bottomHeightPx.toDp() }
    val topInset = topPadding + with(density) { modelRowHeightPx.toDp() }

    Box(Modifier.fillMaxSize()) {
        if (conversation.messages.isEmpty()) {
            Box(Modifier.fillMaxSize().backdropSource(backdrop).padding(top = topInset, bottom = bottomInset)) {
                EmptyPanel(character?.name ?: "叙", character?.let { "与${it.name}开始对话" } ?: "角色不可用",
                    if (character != null) "写下第一句话，或添加附件开启这段故事。" else "此会话的角色已不可用，现有消息仍可查看。")
            }
        } else {
            val latestAssistantId = conversation.messages.lastOrNull()?.takeIf { it.role == Role.ASSISTANT }?.id
            val reversedMessages = remember(conversation.messages) { conversation.messages.asReversed() }
            val batchGap = with(density) { 20.toDp() }
            LazyColumn(
                modifier = Modifier.fillMaxSize().backdropSource(backdrop),
                state = listState, reverseLayout = true,
                contentPadding = PaddingValues(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp, Alignment.Bottom)
            ) {
                item(key = "bottom-inset") { Spacer(Modifier.height(bottomInset)) }
                itemsIndexed(reversedMessages, key = { _, message -> message.id }) { index, message ->
                    val retryInPlace = index == 0
                    val older = reversedMessages.getOrNull(index + 1)
                    val newer = reversedMessages.getOrNull(index - 1)
                    val continuesBatch = older != null && older.role == message.role &&
                        kotlin.math.abs(older.time - message.time) <= 500
                    val hasNewerInBatch = newer != null && newer.role == message.role &&
                        kotlin.math.abs(newer.time - message.time) <= 500
                    MessageItem(
                        modifier = Modifier.animateItem(
                            fadeInSpec = tween(Motion.Medium),
                            placementSpec = null,
                            fadeOutSpec = tween(Motion.Short)
                        ),
                        message = message,
                        showHeader = !continuesBatch,
                        showOptionAction = !hasNewerInBatch,
                        topGap = if (continuesBatch) batchGap else 17.dp,
                        characterName = character?.name ?: "角色",
                        active = currentGeneration?.takeIf { it.messageId == message.id },
                        enableGeneration = !busy && provider != null && character != null,
                        enableOptionGeneration = !busy && optionsProvider != null && character != null,
                        enableOptions = canSendText && message.id == latestAssistantId,
                        onOption = { submit(it, fromDraft = false) },
                        onEdit = { editId = message.id },
                        onRegenerate = { regenerateId = message.id },
                        onRetryBody = {
                            if (retryInPlace) controller.retryReply(conversation.id, message.id)
                            else regenerateId = message.id
                        },
                        onRetryOptions = { controller.retryOptions(conversation.id, message.id) },
                        onBranch = {
                            runCatching { controller.store.branch(conversation.id, message.id) }
                                .onSuccess(onNavigate)
                                .onFailure { controller.report("无法创建剧情分支") }
                        },
                        onSources = { sourcesId = message.id }
                    )
                }
                item(key = "top-inset") { Spacer(Modifier.height(topInset)) }
            }
        }

        Surface(
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(top = topPadding)
                .onSizeChanged { modelRowHeightPx = it.height },
            color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.9f),
            contentColor = MaterialTheme.colorScheme.onSurface
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    listOfNotNull(provider?.model ?: "未设置正文模型",
                        optionsProvider?.takeIf { it.id != provider?.id }?.let { "选项 · ${it.model}" })
                        .joinToString("   /   "),
                    Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(if (provider == null) onSettings else onDetails) { Text(if (provider == null) "配置模型" else "会话模型") }
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .onSizeChanged { bottomHeightPx = it.height }
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
        ) {
            AnimatedVisibility(
                visible = generation != null,
                enter = fadeIn(tween(Motion.Short)) + expandVertically(tween(Motion.Medium)),
                exit = fadeOut(tween(Motion.Short)) + shrinkVertically(tween(Motion.Short))
            ) {
                Surface(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    tonalElevation = 3.dp
                ) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
                        Text(currentGeneration?.stage ?: "另一个会话正在生成", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                        TextButton(controller::stop) { Text("停止生成") }
                    }
                }
            }
            GlassSurface(
                backdrop = backdrop,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                shape = RoundedCornerShape(28.dp),
                tint = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    AnimatedVisibility(
                        visible = attachments.isNotEmpty(),
                        enter = fadeIn(tween(Motion.Short)) + expandVertically(tween(Motion.Medium)),
                        exit = fadeOut(tween(Motion.Short)) + shrinkVertically(tween(Motion.Short))
                    ) {
                        Column(Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            attachments.forEach { attachment ->
                                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                    Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text("${attachment.name} · ${Formatter.formatShortFileSize(context, attachment.size)}",
                                                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                                            attachmentIssues[attachment.id]?.let {
                                                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                        GlyphButton("×", "移除附件 ${attachment.name}", {
                                            attachmentDrafts.replace(conversation.id,
                                                attachmentDrafts.drafts.value.attachmentsFor(conversation.id).filterNot { it.id == attachment.id })
                                        })
                                    }
                                }
                            }
                        }
                    }
                    if (overSize) Text("附件合计超过 12 MiB，请移除部分附件。", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                    if (imports > 0) Text("正在导入 $imports 个附件…", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box {
                            val canAddAttachments = !batchMode && attachments.size + imports < 5
                            GlyphButton("＋", "添加附件或触发消息", { attachMenu = true })
                            DropdownMenu(attachMenu, { attachMenu = false }) {
                                DropdownMenuItem({ Text("图片") }, {
                                    attachMenu = false
                                    imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                }, enabled = canAddAttachments)
                                DropdownMenuItem({ Text("视频") }, {
                                    attachMenu = false
                                    videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                                }, enabled = canAddAttachments)
                                DropdownMenuItem({ Text("音频") }, {
                                    attachMenu = false
                                    audioPicker.launch(arrayOf("audio/*"))
                                }, enabled = canAddAttachments)
                                DropdownMenuItem({ Text("文件") }, {
                                    attachMenu = false
                                    filePicker.launch(arrayOf("*/*"))
                                }, enabled = canAddAttachments)
                                HorizontalDivider()
                                DropdownMenuItem(text = {
                                    Column {
                                        Text("投出骰子")
                                        Text("不发送内容，手动触发主动消息", style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }, onClick = {
                                    attachMenu = false
                                    triggerProactive()
                                }, enabled = canSendText)
                            }
                        }
                        TextButton({
                            if (!batchMode && attachments.isNotEmpty()) {
                                controller.report("多条消息模式暂不支持附件，请先移除已添加的附件。")
                            } else {
                                batchMode = !batchMode
                                if (!batchMode) batchDrafts = emptyList()
                            }
                        }, enabled = canSendText) { Text(if (batchMode) "单条" else "多条") }
                        OutlinedTextField(
                            draft, { draft = it }, Modifier.weight(1f),
                            placeholder = { Text("输入消息…") },
                            shape = MaterialTheme.shapes.large, minLines = 1, maxLines = 4
                        )
                        val sendInteraction = remember { MutableInteractionSource() }
                        Button({ if (batchMode) submitBatch() else submit(draft, fromDraft = true) },
                            Modifier.padding(bottom = 2.dp).pressScale(sendInteraction),
                            enabled = if (batchMode) canSendText && (batchDrafts + draft).count { it.isNotBlank() } >= 2
                            else canSendDraft && (draft.isNotBlank() || attachments.isNotEmpty()),
                            interactionSource = sendInteraction,
                            contentPadding = PaddingValues(horizontal = 13.dp, vertical = 8.dp)) { Text("发送") }
                    }
                    AnimatedVisibility(
                        visible = batchMode,
                        enter = fadeIn(tween(Motion.Short)) + expandVertically(tween(Motion.Medium)),
                        exit = fadeOut(tween(Motion.Short)) + shrinkVertically(tween(Motion.Short))
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Text("多条消息会一次发送，AI 不会自动生成回复选项。当前 ${batchDrafts.size + if (draft.isBlank()) 0 else 1} 条。",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            batchDrafts.forEachIndexed { index, item ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("${index + 1}", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelLarge)
                                    Text(item, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    TextButton({ batchDrafts = batchDrafts.filterIndexed { i, _ -> i != index } }) { Text("移除") }
                                }
                            }
                            if (draft.isNotBlank()) {
                                TextButton({ batchDrafts = batchDrafts + draft.trim(); draft = "" }) { Text("将当前输入加入队列") }
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = !atLatest && conversation.messages.isNotEmpty(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset + 12.dp),
            enter = fadeIn(tween(Motion.Short)) + scaleIn(tween(Motion.Medium), initialScale = 0.85f),
            exit = fadeOut(tween(Motion.Short)) + scaleOut(tween(Motion.Short), targetScale = 0.85f)
        ) {
            GlassSurface(
                backdrop = backdrop,
                shape = MaterialTheme.shapes.extraLarge,
                tint = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f),
                blur = 22.dp
            ) {
                TextButton({ coroutineScope.launch { listState.animateScrollToItem(0) } }) { Text("↓ 最新消息") }
            }
        }
    }

    conversation.messages.find { it.id == editId }?.let { message ->
        var text by rememberSaveable(message.id) { mutableStateOf(message.text) }
        val editAttachmentsValid = provider != null && message.attachments.all { AttachmentSupport.problem(provider, it) == null }
        AlertDialog(onDismissRequest = { editId = null }, title = { Text("编辑消息") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("修改后的消息将在新剧情分支中重新请求回复，原会话保持不变。")
                OutlinedTextField(text, { text = it }, label = { Text("消息正文") }, minLines = 3, maxLines = 7)
                if (!editAttachmentsValid && provider != null) {
                    Text("当前正文模型无法处理原消息的附件。请先切换模型。", color = MaterialTheme.colorScheme.error)
                }
            }
        }, confirmButton = {
            Button(enabled = editAttachmentsValid && (text.isNotBlank() || message.attachments.isNotEmpty()) && !busy, onClick = {
                controller.editAndReply(conversation.id, message.id, text.trim())?.let {
                    editId = null
                    onNavigate(it)
                }
            }) { Text("创建分支并回复") }
        }, dismissButton = { TextButton({ editId = null }) { Text("取消") } })
    }

    conversation.messages.find { it.id == regenerateId }?.let { message ->
        ConfirmAction("重新生成回复？", "新的回复会保存在剧情分支中，原有消息保持不变。", "创建分支并生成",
            { regenerateId = null }) {
            controller.regenerate(conversation.id, message.id)?.let {
                regenerateId = null
                onNavigate(it)
            }
        }
    }

    conversation.messages.find { it.id == sourcesId }?.let { message ->
        SourcesDialog(message.sources, onDismiss = { sourcesId = null }, onProblem = controller::report)
    }
}

@Composable
private fun MessageItem(
    modifier: Modifier = Modifier,
    message: Message,
    showHeader: Boolean,
    showOptionAction: Boolean,
    topGap: Dp,
    characterName: String,
    active: Generation?,
    enableGeneration: Boolean,
    enableOptionGeneration: Boolean,
    enableOptions: Boolean,
    onOption: (String) -> Unit,
    onEdit: () -> Unit,
    onRegenerate: () -> Unit,
    onRetryBody: () -> Unit,
    onRetryOptions: () -> Unit,
    onBranch: () -> Unit,
    onSources: () -> Unit
) {
    val user = message.role == Role.USER
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val timeLabel = remember(message.time) {
        DateFormat.getTimeInstance(DateFormat.SHORT, Locale.SIMPLIFIED_CHINESE).format(Date(message.time))
    }
    val corner = 19.dp
    val smallCorner = 5.dp
    val bubble = if (user) RoundedCornerShape(corner, smallCorner, corner, corner)
    else RoundedCornerShape(smallCorner, corner, corner, corner)
    Column(modifier.fillMaxWidth().padding(top = topGap), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
        if (showHeader) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                if (!user) IdentityMark(characterName, 28)
                Text(if (user) "你" else characterName, Modifier.widthIn(max = 190.dp), style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                Text(timeLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (message.proactive) Text("主动消息", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Box {
                    GlyphButton("⋯", "消息操作", { menu = true })
                    MessageActionsMenu(menu, { menu = false }, message, user, enableGeneration,
                        enableOptionGeneration, onEdit, onRegenerate, onRetryOptions, onBranch)
                }
            }
        }
        Box(Modifier.fillMaxWidth(if (user) 0.87f else 0.94f)) {
        Surface(
            modifier = Modifier.fillMaxWidth(), shape = bubble,
            color = if (user) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = if (user) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
        ) {
            Column(Modifier.padding(start = 15.dp, end = if (showHeader) 15.dp else 32.dp, top = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!user && !message.reasoningSummary.isNullOrBlank()) {
                    var expanded by rememberSaveable(message.id) { mutableStateOf(false) }
                    val duration = formatReasoningDuration(message.reasoningDurationMs)
                    val thinking = message.state == MessageState.GENERATING && message.text.isBlank()
                    val title = if (thinking) "正在深度思考($duration)" else "已深度思考($duration)"
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().clickable(
                                onClickLabel = if (expanded) "折叠思考内容" else "展开思考内容",
                                role = androidx.compose.ui.semantics.Role.Button,
                            ) { expanded = !expanded }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Text(if (expanded) "⌄" else "›", color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.titleMedium)
                            Text(title,
                                Modifier.weight(1f), color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelLarge)
                            Text("点击${if (expanded) "折叠" else "展开"}", color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall)
                        }
                        AnimatedVisibility(
                            visible = expanded,
                            enter = fadeIn(tween(Motion.Short)) + expandVertically(tween(Motion.Medium)),
                            exit = fadeOut(tween(Motion.Short)) + shrinkVertically(tween(Motion.Short))
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                SelectionContainer {
                                    Text(message.reasoningSummary.orEmpty(), style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                if (message.text.isNotBlank()) SelectionContainer { Text(message.text, style = MaterialTheme.typography.bodyLarge) }
                message.attachments.forEach { attachment ->
                    Text("附件 · ${attachment.name} · ${Formatter.formatShortFileSize(context, attachment.size)}",
                        style = MaterialTheme.typography.bodySmall)
                }
                when (message.state) {
                    MessageState.GENERATING -> if (message.text.isBlank()) {
                        Text(active?.stage ?: "正在生成回复…", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    MessageState.STOPPED, MessageState.FAILED -> {
                        val stopped = message.state == MessageState.STOPPED
                        Text(message.error.ifBlank { if (stopped) "回复已停止" else "回复生成失败" },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (stopped) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                        if (!user && !message.proactive) TextButton(onRetryBody, enabled = enableGeneration) { Text("重试回复") }
                    }
                    MessageState.COMPLETE -> if (message.text.isBlank() && message.attachments.isEmpty()) {
                        Text("无正文", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (message.sources.isNotEmpty()) TextButton(onSources) { Text("查看来源（${message.sources.size}）") }
            }
        }
            if (!showHeader) {
                Box(Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 2.dp).size(28.dp)
                    .clickable(onClickLabel = "消息操作") { menu = true }, contentAlignment = Alignment.Center) {
                    Text("⋯", style = MaterialTheme.typography.labelLarge,
                        color = if (user) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.65f)
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                    MessageActionsMenu(menu, { menu = false }, message, user, enableGeneration,
                        enableOptionGeneration, onEdit, onRegenerate, onRetryOptions, onBranch)
                }
            }
        }
        if (!user && message.state == MessageState.COMPLETE) {
            when (message.optionState) {
                OptionState.GENERATING -> {
                    Text(active?.stage ?: "正在生成后续选项…", Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    if (!active?.preview.isNullOrBlank()) {
                        Text(active?.preview.orEmpty().takeLast(420), Modifier.padding(top = 4.dp),
                            maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                OptionState.FAILED, OptionState.STOPPED -> {
                    val stopped = message.optionState == OptionState.STOPPED
                    Text(message.optionError.ifBlank { if (stopped) "选项生成已停止" else "选项生成失败" }, Modifier.padding(top = 8.dp),
                        color = if (stopped) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelMedium)
                    TextButton(onRetryOptions, enabled = enableOptionGeneration) { Text("重试选项") }
                }
                OptionState.COMPLETE -> if (message.options.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth(0.94f).padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(if (enableOptions) "选择下一步" else "后续选项", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary)
                        message.options.forEach { option ->
                            OutlinedButton({ onOption(option) }, Modifier.fillMaxWidth(), enabled = enableOptions,
                                shape = MaterialTheme.shapes.medium) {
                                Text(option, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                if (enableOptions) Text("›", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }
                OptionState.NONE -> if (showOptionAction && message.role == Role.ASSISTANT &&
                    message.text.isNotBlank() && message.options.isEmpty()) {
                    TextButton(onRetryOptions, enabled = enableOptionGeneration, modifier = Modifier.padding(top = 8.dp)) {
                        Text("生成回复选项")
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageActionsMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    message: Message,
    user: Boolean,
    enableGeneration: Boolean,
    enableOptionGeneration: Boolean,
    onEdit: () -> Unit,
    onRegenerate: () -> Unit,
    onRetryOptions: () -> Unit,
    onBranch: () -> Unit
) {
    DropdownMenu(expanded, onDismiss) {
        if (user) {
            DropdownMenuItem({ Text("编辑并重新回复") }, { onDismiss(); onEdit() }, enabled = enableGeneration)
        } else if (message.state == MessageState.COMPLETE && !message.proactive) {
            DropdownMenuItem({ Text("重新生成回复") }, { onDismiss(); onRegenerate() }, enabled = enableGeneration)
            if (message.optionState == OptionState.COMPLETE || message.optionState == OptionState.NONE) {
                DropdownMenuItem({ Text("生成回复选项") }, { onDismiss(); onRetryOptions() }, enabled = enableOptionGeneration)
            }
        }
        DropdownMenuItem({ Text("从此处创建剧情分支") }, { onDismiss(); onBranch() })
    }
}

@Composable
internal fun ConversationDetails(
    library: Library,
    conversation: Conversation,
    controller: ChatController,
    onDismiss: () -> Unit,
    onOpenSource: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onDelete: () -> Unit
) {
    val generation by controller.generation.collectAsStateWithLifecycle()
    val editable = generation?.conversationId != conversation.id
    val sourceConversation = library.conversations.find { it.id == conversation.sourceId }
    val sourceMessageIndex = sourceConversation?.messages?.indexOfFirst { it.id == conversation.branchMessageId } ?: -1
    val defaultOptions = library.providers.find { it.id == library.settings.optionsProviderId }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("会话详情") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ProviderChoice("正文模型", library.providerFor(conversation), conversation.providerId,
                    "使用全局默认", library.providers, editable) { id ->
                    controller.store.updateConversation(conversation.id) { it.copy(providerId = id) }
                }
                ProviderChoice("选项模型", library.optionsFor(conversation), conversation.optionsProviderId,
                    if (defaultOptions == null) "沿用正文模型" else "使用全局选项模型", library.providers, editable) { id ->
                    controller.store.updateConversation(conversation.id) { it.copy(optionsProviderId = id) }
                }
                if (library.providers.isEmpty()) TextButton(onOpenSettings) { Text("前往设置配置模型") }
                if (!editable) Text("生成完成后可更换本会话的模型。", style = MaterialTheme.typography.bodySmall)
                if (conversation.sourceId != null) {
                    HorizontalDivider()
                    Text("剧情分支", style = MaterialTheme.typography.titleSmall)
                    Text(when {
                        sourceConversation == null -> "源会话不可用"
                        sourceMessageIndex >= 0 -> "从「${sourceConversation.displayTitle()}」的第 ${sourceMessageIndex + 1} 条消息分出"
                        else -> "源会话 · ${sourceConversation.displayTitle()}"
                    }, style = MaterialTheme.typography.bodySmall)
                    if (sourceConversation != null) TextButton({ onOpenSource(sourceConversation.id) }) { Text("打开源会话") }
                }
                HorizontalDivider()
                Text("会话摘要", style = MaterialTheme.typography.titleSmall)
                if (conversation.summary.isBlank()) {
                    Text("此会话尚无自动摘要。", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("已归纳 ${conversation.summarizedCount} 条较早的消息。", style = MaterialTheme.typography.labelMedium)
                    SelectionContainer { Text(conversation.summary, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("关闭") } },
        dismissButton = {
            TextButton(onDelete, enabled = editable) {
                Text("删除会话", color = if (editable) MaterialTheme.colorScheme.error else Color.Unspecified)
            }
        }
    )
}

@Composable
private fun ProviderChoice(
    title: String,
    effective: Provider?,
    selectedId: String?,
    defaultLabel: String,
    providers: List<Provider>,
    editable: Boolean,
    onChoice: (String?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Text(title, style = MaterialTheme.typography.titleSmall)
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton({ expanded = true }, Modifier.fillMaxWidth(), enabled = editable && providers.isNotEmpty(),
            shape = MaterialTheme.shapes.medium) {
            Text(if (selectedId == null) defaultLabel else effective?.name ?: "配置不可用", Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("▾")
        }
        DropdownMenu(expanded, { expanded = false }) {
            DropdownMenuItem({ Text(if (selectedId == null) "✓ $defaultLabel" else defaultLabel) }, {
                expanded = false
                onChoice(null)
            })
            providers.forEach { provider ->
                DropdownMenuItem(text = {
                    Column {
                        Text(if (provider.id == selectedId) "✓ ${provider.name}" else provider.name)
                        Text(provider.model, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }, onClick = {
                    expanded = false
                    onChoice(provider.id)
                })
            }
        }
    }
    Text(effective?.let { "当前 · ${it.name} / ${it.model}" } ?: "尚无可用模型", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SourcesDialog(sources: List<Source>, onDismiss: () -> Unit, onProblem: (String) -> Unit) {
    val uriHandler = LocalUriHandler.current
    AlertDialog(onDismissRequest = onDismiss, title = { Text("联网来源") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            sources.forEachIndexed { index, source ->
                if (index > 0) HorizontalDivider()
                Text(source.title.ifBlank { "未命名来源" }, style = MaterialTheme.typography.titleSmall)
                if (source.snippet.isNotBlank()) SelectionContainer { Text(source.snippet, style = MaterialTheme.typography.bodySmall) }
                if (source.url.isNotBlank()) {
                    SelectionContainer { Text(source.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    val valid = remember(source.url) {
                        runCatching { URI(source.url) }.getOrNull()?.let { uri ->
                            uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") &&
                                !uri.host.isNullOrBlank() && uri.userInfo == null
                        } == true
                    }
                    if (valid) TextButton({
                        runCatching { uriHandler.openUri(source.url) }.onFailure { onProblem("无法打开来源链接") }
                    }) { Text("打开链接 ↗") }
                }
            }
        }
    }, confirmButton = { TextButton(onDismiss) { Text("关闭") } })
}
