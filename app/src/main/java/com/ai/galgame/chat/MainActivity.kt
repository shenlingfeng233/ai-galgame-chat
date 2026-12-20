package com.ai.galgame.chat

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Shapes
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val controller: ChatController by viewModels()
    private val attachmentDrafts: AttachmentDrafts by viewModels()
    private var conversationRequest by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) conversationRequest = intent.getStringExtra("conversationId")
        setContent {
            val context = LocalContext.current
            val view = LocalView.current
            var dynamicColor by remember { mutableStateOf(ThemeStore.dynamicColor(context)) }
            var darkMode by remember { mutableStateOf(ThemeStore.darkMode(context)) }
            var oledBlack by remember { mutableStateOf(ThemeStore.oledBlack(context)) }
            val dark = isDarkTheme(darkMode)
            SideEffect {
                val window = (view.context as? Activity)?.window ?: return@SideEffect
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            MaterialTheme(
                colorScheme = appColorScheme(dynamicColor, darkMode, oledBlack),
                shapes = AppShapes
            ) {
                var welcomed by rememberSaveable { mutableStateOf(WelcomeStore.seen(context)) }
                // 根容器显式提供内容色：Surface 的 contentColorFor 只匹配精确的主题色，
                // 自定义颜色（如带透明度的颜色）会得到 Unspecified，未指定颜色的 Text 会退回黑色。
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground
                ) {
                    if (welcomed) {
                        ChatShell(controller, attachmentDrafts, conversationRequest, dynamicColor, {
                            ThemeStore.setDynamicColor(context, it)
                            dynamicColor = it
                        }, darkMode, {
                            ThemeStore.setDarkMode(context, it)
                            darkMode = it
                        }, oledBlack, {
                            ThemeStore.setOledBlack(context, it)
                            oledBlack = it
                        }) { conversationRequest = null }
                    }
                    AnimatedVisibility(
                        visible = !welcomed,
                        enter = fadeIn(tween(Motion.Short)),
                        exit = fadeOut(tween(Motion.Long))
                    ) {
                        WelcomeScreen(onStart = {
                            WelcomeStore.markSeen(context)
                            welcomed = true
                        })
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        conversationRequest = intent.getStringExtra("conversationId")
    }
}

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

private enum class Page(val title: String, val symbol: String) {
    Chat("聊天", "◇"), NewChat("新建聊天", "+"), Characters("角色管理", "◉"),
    History("历史会话", "◷"), Memories("记忆管理", "▤"), Settings("设置", "⚙"),
    CharacterEditor("编辑角色", "◉")
}

private data class Screen(val page: Page, val conversationId: String?, val editorId: String?, val settingsSection: SettingsPage?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatShell(
    controller: ChatController,
    attachmentDrafts: AttachmentDrafts,
    conversationRequest: String?,
    dynamicColor: Boolean,
    onDynamicColorChange: (Boolean) -> Unit,
    darkMode: DarkMode,
    onDarkModeChange: (DarkMode) -> Unit,
    oledBlack: Boolean,
    onOledBlackChange: (Boolean) -> Unit,
    consumeRequest: () -> Unit
) {
    val library by controller.state.collectAsStateWithLifecycle()
    val generation by controller.generation.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(Page.Chat) }
    var conversationId by rememberSaveable { mutableStateOf<String?>(null) }
    var characterEditorId by rememberSaveable { mutableStateOf<String?>(null) }
    var characterEditorBack by rememberSaveable { mutableStateOf(Page.Characters) }
    var memoryCharacterId by rememberSaveable { mutableStateOf<String?>(null) }
    var conversationDetails by rememberSaveable { mutableStateOf(false) }
    var deleteConversationId by rememberSaveable { mutableStateOf<String?>(null) }
    var settingsSection by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val drafts = rememberSaveableStateHolder()
    val focus = LocalFocusManager.current
    val backdrop = rememberBackdrop()
    val barHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp

    val conversation = library.conversations.find { it.id == conversationId }
        ?: library.conversations.maxByOrNull { it.updated }
    val character = library.characters.find { it.id == conversation?.characterId }
    val screen = Screen(page, conversation?.id?.takeIf { page == Page.Chat }, characterEditorId.takeIf { page == Page.CharacterEditor },
        settingsSection.takeIf { page == Page.Settings })

    fun openConversation(id: String) {
        conversationId = id
        conversationDetails = false
        page = Page.Chat
    }

    fun openSettings() {
        settingsSection = null
        page = Page.Settings
    }

    fun openEditor(characterId: String?) {
        characterEditorBack = page
        characterEditorId = characterId
        page = Page.CharacterEditor
    }

    fun navigateBack() {
        when {
            page == Page.Settings && settingsSection != null -> settingsSection = null
            page == Page.CharacterEditor -> page = characterEditorBack
            else -> page = Page.Chat
        }
    }

    fun confirmConversationDeletion(id: String) {
        conversationDetails = false
        deleteConversationId = id
    }

    LaunchedEffect(screen) { focus.clearFocus() }
    LaunchedEffect(conversation?.id, conversationRequest) {
        if (conversationRequest == null) conversationId = conversation?.id
    }
    LaunchedEffect(conversationRequest, library.conversations.any { it.id == conversationRequest }) {
        if (conversationRequest != null && library.conversations.any { it.id == conversationRequest }) {
            openConversation(conversationRequest)
            drawer.close()
            consumeRequest()
        }
    }
    LaunchedEffect(controller) {
        controller.notice.filterNotNull().collectLatest { message ->
            snackbar.showSnackbar(message)
            if (controller.notice.value == message) controller.clearNotice()
        }
    }
    BackHandler(drawer.isOpen || page != Page.Chat) {
        if (drawer.isOpen) scope.launch { drawer.close() } else navigateBack()
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.widthIn(max = 320.dp)
                    .clip(RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp))
                    .backdropBlur(backdrop, 30.dp),
                drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
                drawerContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                drawerContentColor = MaterialTheme.colorScheme.onSurface
            ) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                    Spacer(Modifier.height(20.dp))
                    IdentityMark("叙", 46)
                    Spacer(Modifier.height(12.dp))
                    Text("叙间", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Text("AI 角色聊天", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(20.dp))
                    val routes = listOf(Page.NewChat, Page.Chat, Page.Characters, Page.History, Page.Memories, Page.Settings)
                    routes.forEach { route ->
                        NavigationDrawerItem(
                            label = { Text(route.title) },
                            icon = { Text(route.symbol, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleLarge) },
                            selected = page == route || (page == Page.CharacterEditor && route == Page.Characters),
                            onClick = {
                                settingsSection = null
                                page = route
                                scope.launch { drawer.close() }
                            },
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                    val recent = library.conversations.sortedByDescending { it.updated }.take(4)
                    if (recent.isNotEmpty()) {
                        HorizontalDivider(Modifier.padding(vertical = 12.dp))
                        Text("最近会话", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge)
                        recent.forEach { session ->
                            NavigationDrawerItem(
                                label = { Text(session.displayTitle(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                selected = page == Page.Chat && session.id == conversation?.id,
                                onClick = {
                                    openConversation(session.id)
                                    scope.launch { drawer.close() }
                                }
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    ) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            AmbientBackdrop(Modifier.fillMaxSize())
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
                topBar = {},
                snackbarHost = { SnackbarHost(snackbar, Modifier.imePadding()) }
            ) { padding ->
                Box(Modifier.fillMaxSize().backdropSource(backdrop), contentAlignment = Alignment.TopCenter) {
                    AnimatedContent(
                        targetState = screen,
                        modifier = Modifier.widthIn(max = 950.dp).fillMaxSize().clipToBounds(),
                        transitionSpec = {
                            val returning = initialState.page == Page.CharacterEditor ||
                                (targetState.page == Page.Chat && initialState.page != Page.Chat) ||
                                (initialState.page == Page.Settings && initialState.settingsSection != null &&
                                    targetState.settingsSection == null)
                            val direction = if (returning) -1 else 1
                            val enter = fadeIn(tween(220, delayMillis = 40)) +
                                slideInHorizontally(tween(320, easing = FastOutSlowInEasing)) { it / 12 * direction } +
                                scaleIn(tween(320, easing = FastOutSlowInEasing), initialScale = 0.965f)
                            val exit = fadeOut(tween(170)) +
                                slideOutHorizontally(tween(240, easing = FastOutSlowInEasing)) { -it / 20 * direction } +
                                scaleOut(tween(240, easing = FastOutSlowInEasing), targetScale = 0.985f)
                            (enter togetherWith exit).using(SizeTransform(clip = false))
                        },
                        label = "Chat navigation"
                    ) { destination ->
                        val fullBleed = destination.page == Page.Chat
                        Box(
                            if (fullBleed) Modifier.fillMaxSize()
                            else Modifier.fillMaxSize().padding(top = barHeight, bottom = padding.calculateBottomPadding())
                        ) {
                            when (destination.page) {
                                Page.Chat -> {
                                    val session = library.conversations.find { it.id == destination.conversationId }
                                    if (session != null) drafts.SaveableStateProvider(session.id) {
                                        ConversationScreen(library, session, library.characters.find { it.id == session.characterId },
                                            generation, controller, attachmentDrafts, barHeight,
                                            ::openConversation,
                                            onSettings = ::openSettings,
                                            onDetails = { conversationDetails = true })
                                    } else if (destination.conversationId == null) EmptyPanel(
                                        "叙", "开启一段故事", "先选择一个角色，再开始你们的对话。", "新建聊天"
                                    ) {
                                        page = Page.NewChat
                                    }
                                }
                                Page.NewChat, Page.Characters -> CharacterList(
                                    library = library,
                                    chooseForChat = destination.page == Page.NewChat,
                                    onNew = { openEditor(null) },
                                    onEdit = { openEditor(it.id) },
                                    onChat = { role ->
                                        runCatching { controller.store.createConversation(role.id) }
                                            .onSuccess(::openConversation)
                                            .onFailure { controller.report("无法新建会话") }
                                    },
                                    onMemory = {
                                        memoryCharacterId = it.id
                                        page = Page.Memories
                                    },
                                    onDelete = { role ->
                                        val sessions = library.conversations.filter { it.characterId == role.id }
                                        if (sessions.any { it.id == controller.generation.value?.conversationId }) {
                                            controller.report("请先停止该角色正在进行的生成")
                                        } else {
                                            controller.deleteCharacter(role.id)
                                            if (controller.state.value.characters.none { it.id == role.id }) sessions.forEach { session ->
                                                drafts.removeState(session.id)
                                                attachmentDrafts.clear(session.id)
                                            }
                                        }
                                    }
                                )
                                Page.CharacterEditor -> {
                                    val editing = library.characters.find { it.id == destination.editorId }
                                    if (destination.editorId != null && editing == null) {
                                        EmptyPanel("◉", "找不到此角色", "角色可能已被删除。", "返回", ::navigateBack)
                                    } else {
                                        CharacterEditor(editing, ::navigateBack) {
                                            controller.saveCharacter(it)
                                            val saved = controller.state.value.characters.find { character -> character.id == it.id }
                                            if (saved?.copy(updated = it.updated) == it) navigateBack()
                                        }
                                    }
                                }
                                Page.History -> HistoryScreen(library, ::openConversation, { page = Page.NewChat },
                                    onRename = { id, title ->
                                        runCatching { controller.store.updateConversation(id) { it.copy(title = title) } }
                                            .onFailure { controller.report("无法保存会话标题") }
                                    },
                                    onDelete = ::confirmConversationDeletion)
                                Page.Memories -> MemoryScreen(library, memoryCharacterId,
                                    onSelect = { memoryCharacterId = it },
                                    onCreateCharacter = { openEditor(null) },
                                    onSave = { memory ->
                                        runCatching { controller.store.putMemory(memory) }
                                            .onFailure { controller.report("无法保存记忆") }.isSuccess
                                    },
                                    onDelete = { id ->
                                        runCatching { controller.store.deleteMemory(id) }
                                            .onFailure { controller.report("无法删除记忆") }
                                    })
                                Page.Settings -> SettingsScreen(
                                    library, controller,
                                    section = destination.settingsSection,
                                    onSectionChange = { settingsSection = it },
                                    dynamicColor = dynamicColor,
                                    onDynamicColorChange = onDynamicColorChange,
                                    darkMode = darkMode,
                                    onDarkModeChange = onDarkModeChange,
                                    oledBlack = oledBlack,
                                    onOledBlackChange = onOledBlackChange,
                                )
                            }
                        }
                    }
                }
            }
            GlassSurface(
                backdrop = backdrop,
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                shape = RectangleShape,
                tint = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                blur = 30.dp,
                border = false
            ) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                    title = {
                        Column {
                            val title = when (page) {
                                Page.Chat -> conversation?.displayTitle() ?: "叙间"
                                Page.CharacterEditor -> if (characterEditorId == null) "新建角色" else "编辑角色"
                                Page.Settings -> settingsSection?.title ?: Page.Settings.title
                                else -> page.title
                            }
                            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (page == Page.Chat && conversation != null) {
                                Text(
                                    listOfNotNull(character?.name, "剧情分支".takeIf { conversation.sourceId != null })
                                        .joinToString(" · ").ifBlank { "AI 角色聊天" },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        if (page == Page.CharacterEditor || (page == Page.Settings && settingsSection != null)) {
                            GlyphButton("‹", "返回", ::navigateBack)
                        } else {
                            GlyphButton("☰", "打开导航", { scope.launch { drawer.open() } })
                        }
                    },
                    actions = {
                        when (page) {
                            Page.Chat -> {
                                GlyphButton("+", "新建聊天", { page = Page.NewChat })
                                if (conversation != null) GlyphButton("⋯", "会话详情", { conversationDetails = true })
                            }
                            Page.Characters -> GlyphButton("+", "新建角色", { openEditor(null) })
                            else -> Unit
                        }
                    }
                )
            }
        }
    }

    if (page == Page.Chat && conversationDetails && conversation != null) {
        ConversationDetails(
            library, conversation, controller,
            onDismiss = { conversationDetails = false },
            onOpenSource = ::openConversation,
            onOpenSettings = {
                conversationDetails = false
                openSettings()
            },
            onDelete = { confirmConversationDeletion(conversation.id) }
        )
    }
    library.conversations.find { it.id == deleteConversationId }?.let { session ->
        ConfirmAction("删除会话？",
            "「${session.displayTitle()}」的聊天记录将永久删除，已创建的剧情分支会保留。",
            "删除", { deleteConversationId = null }) {
            deleteConversationId = null
            controller.deleteConversation(session.id) {
                drafts.removeState(session.id)
                attachmentDrafts.clear(session.id)
            }
        }
    }
}

@Composable
internal fun GlyphButton(symbol: String, label: String, onClick: () -> Unit, enabled: Boolean = true) {
    val icon = when (symbol) {
        "☰" -> Icons.Default.Menu
        "‹" -> Icons.AutoMirrored.Filled.ArrowBack
        "+", "＋" -> Icons.Default.Add
        "×" -> Icons.Default.Close
        "⋯" -> Icons.Default.MoreVert
        else -> null
    }
    IconButton(onClick, modifier = Modifier.semantics { contentDescription = label }, enabled = enabled) {
        if (icon != null) Icon(icon, contentDescription = null)
        else Text(symbol, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
internal fun IdentityMark(name: String, size: Int) {
    val initial = name.trim().ifEmpty { "叙" }.let { it.substring(0, it.offsetByCodePoints(0, 1)) }
    Surface(Modifier.size(size.dp), shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            Text(initial, style = if (size >= 60) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

@Composable
internal fun EmptyPanel(mark: String, title: String, detail: String, action: String? = null, onAction: () -> Unit = {}) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AnimatedVisibility(
            visible = shown,
            enter = fadeIn(tween(Motion.Medium)) +
                scaleIn(tween(Motion.Long, easing = FastOutSlowInEasing), initialScale = 0.9f),
            exit = fadeOut(tween(Motion.Short))
        ) {
            Column(Modifier.widthIn(max = 380.dp).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                IdentityMark(mark, 66)
                Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center)
                if (action != null) Button(onAction) { Text(action) }
            }
        }
    }
}

@Composable
internal fun ConfirmAction(title: String, explanation: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(explanation) },
        confirmButton = { Button(onConfirm) { Text(action) } },
        dismissButton = { TextButton(onDismiss) { Text("取消") } }
    )
}

@Composable
private fun CharacterList(
    library: Library,
    chooseForChat: Boolean,
    onNew: () -> Unit,
    onEdit: (Character) -> Unit,
    onChat: (Character) -> Unit,
    onMemory: (Character) -> Unit,
    onDelete: (Character) -> Unit
) {
    var deletionId by rememberSaveable { mutableStateOf<String?>(null) }
    if (library.characters.isEmpty()) {
        EmptyPanel("◉", "还没有角色", "为角色取个名字，再用自由文本写下人设。", "创建角色", onNew)
    } else {
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (chooseForChat) item {
                Text("选择角色", style = MaterialTheme.typography.headlineSmall)
                Text("每次新建都会开启独立的会话。角色记忆会跨会话保留。",
                    Modifier.padding(top = 4.dp, bottom = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(library.characters.sortedByDescending { it.updated }, key = { it.id }) { character ->
                Surface(modifier = Modifier.animateItem(), shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            IdentityMark(character.name, 44)
                            Column(Modifier.weight(1f)) {
                                Text(character.name, style = MaterialTheme.typography.titleMedium)
                                Text(character.prompt, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (chooseForChat) GlyphButton("›", "与${character.name}新建聊天", { onChat(character) })
                        }
                        if (!chooseForChat) {
                            TextButton({ onChat(character) }) { Text("开始聊天") }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton({ onEdit(character) }) { Text("编辑") }
                                TextButton({ onMemory(character) }) { Text("记忆") }
                                TextButton({ deletionId = character.id }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
            if (chooseForChat) item { OutlinedButton(onNew) { Text("创建角色") } }
        }
    }
    library.characters.find { it.id == deletionId }?.let { character ->
        ConfirmAction("删除角色？", "「${character.name}」及其全部会话、剧情分支和角色记忆将被删除。",
            "删除", onDismiss = { deletionId = null }) {
            deletionId = null
            onDelete(character)
        }
    }
}

@Composable
private fun CharacterEditor(character: Character?, onCancel: () -> Unit, onSave: (Character) -> Unit) {
    val context = LocalContext.current
    var confirmPreset by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable(character?.id) { mutableStateOf(character?.name.orEmpty()) }
    var prompt by rememberSaveable(character?.id) { mutableStateOf(character?.prompt.orEmpty()) }
    var proactive by rememberSaveable(character?.id) { mutableStateOf(character?.proactive ?: false) }
    var time by rememberSaveable(character?.id) { mutableStateOf(character?.time ?: "19:00") }
    var contextual by rememberSaveable(character?.id) { mutableStateOf(character?.contextual ?: false) }
    val validTime = time.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))

    fun loadPreset() {
        if (name.isBlank()) name = "白石澪"
        prompt = context.assets.open("default-persona.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }
            .removePrefix("\uFEFF")
    }

    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 20.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("角色名称") }, singleLine = true)
            if (character == null) OutlinedButton(onClick = {
                if (prompt.isBlank()) loadPreset() else confirmPreset = true
            }) { Text("载入预设 · 白石澪") }
            OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), label = { Text("人设提示词") },
                placeholder = { Text("可以自由描述角色的背景、性格、世界观、表达风格和行为规则。") },
                minLines = 8, maxLines = 16,
                supportingText = { Text("此内容会作为角色的 System Prompt。") })
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("主动消息", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Switch(proactive, { proactive = it }, Modifier.semantics { contentDescription = "启用角色主动消息" })
            }
            if (proactive) {
                OutlinedTextField(time, { time = it }, Modifier.fillMaxWidth(), label = { Text("每日发送时间") },
                    singleLine = true, isError = !validTime, supportingText = { Text("24 小时制，例如 19:00。系统可能延后发送。") })
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("允许情境触发", Modifier.weight(1f))
                    Switch(contextual, { contextual = it }, Modifier.semantics { contentDescription = "允许情境触发" })
                }
                Text("还需在设置中开启全局主动消息。", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onCancel) { Text("取消") }
            Button(enabled = name.isNotBlank() && prompt.isNotBlank() && (!proactive || validTime), onClick = {
                val resolvedTime = if (validTime) time else character?.time ?: "19:00"
                val updated = character?.copy(name = name.trim(), prompt = prompt.trim(), proactive = proactive,
                    time = resolvedTime, contextual = contextual, updated = now())
                    ?: Character(name = name.trim(), prompt = prompt.trim(), proactive = proactive,
                        time = resolvedTime, contextual = contextual)
                onSave(updated)
            }) { Text("保存角色") }
        }
    }
    if (confirmPreset) ConfirmAction("载入预设人设？", "当前填写的人设提示词将被白石澪的人设替换。", "载入", {
        confirmPreset = false
    }) {
        loadPreset()
        confirmPreset = false
    }
}

@Composable
private fun HistoryScreen(
    library: Library,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    val characterNames = library.characters.associate { it.id to it.name }
    val sessions = library.conversations.sortedByDescending { it.updated }.filter {
        it.displayTitle().contains(query.trim(), ignoreCase = true) ||
            characterNames[it.characterId].orEmpty().contains(query.trim(), ignoreCase = true)
    }

    if (library.conversations.isEmpty()) {
        EmptyPanel("◷", "还没有会话", "会话和剧情分支保存在本机，可离线查看。", "新建聊天", onNew)
    } else {
        Column(Modifier.fillMaxSize()) {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                label = { Text("搜索会话标题或角色") }, singleLine = true)
            if (sessions.isEmpty()) {
                EmptyPanel("◷", "没有匹配的会话", "试试其他会话标题或角色名称。")
            } else {
                LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(sessions, key = { it.id }) { session ->
                        var menu by remember { mutableStateOf(false) }
                        Surface(modifier = Modifier.animateItem(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow,
                            onClick = { onOpen(session.id) }) {
                            Row(Modifier.fillMaxWidth().padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                val roleName = characterNames[session.characterId] ?: "未命名角色"
                                IdentityMark(roleName, 42)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(session.displayTitle(), style = MaterialTheme.typography.titleMedium, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis)
                                    val kind = if (session.sourceId != null) "剧情分支" else "${session.messages.size} 条消息"
                                    Text("$roleName · $kind · ${displayDate(session.updated)}", maxLines = 2,
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Box {
                                    GlyphButton("⋯", "会话操作", { menu = true })
                                    androidx.compose.material3.DropdownMenu(menu, { menu = false }) {
                                        androidx.compose.material3.DropdownMenuItem({ Text("重命名") }, { menu = false; renameId = session.id })
                                        androidx.compose.material3.DropdownMenuItem({ Text("删除会话", color = MaterialTheme.colorScheme.error) },
                                            { menu = false; onDelete(session.id) })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    library.conversations.find { it.id == renameId }?.let { session ->
        var title by rememberSaveable(session.id) { mutableStateOf(session.displayTitle()) }
        AlertDialog(onDismissRequest = { renameId = null }, title = { Text("重命名会话") }, text = {
            OutlinedTextField(title, { title = it }, label = { Text("标题") }, singleLine = true)
        }, confirmButton = {
            Button({ onRename(session.id, title.trim()); renameId = null }, enabled = title.isNotBlank()) { Text("保存") }
        }, dismissButton = { TextButton({ renameId = null }) { Text("取消") } })
    }
}

@Composable
private fun MemoryScreen(
    library: Library,
    selectedCharacterId: String?,
    onSelect: (String) -> Unit,
    onCreateCharacter: () -> Unit,
    onSave: (CharacterMemory) -> Boolean,
    onDelete: (String) -> Unit
) {
    val owner = library.characters.find { it.id == selectedCharacterId } ?: library.characters.firstOrNull()
    if (owner == null) {
        EmptyPanel("▤", "还没有可管理的记忆", "先创建角色，再为角色添加跨会话记忆。", "创建角色", onCreateCharacter)
        return
    }
    var editId by rememberSaveable(owner.id) { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable(owner.id) { mutableStateOf<String?>(null) }
    var ownerMenu by remember { mutableStateOf(false) }
    val memories = library.memories.filter { it.characterId == owner.id }.sortedByDescending { it.updated }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                OutlinedButton({ ownerMenu = true }) {
                    Text("${owner.name}  ▾", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                androidx.compose.material3.DropdownMenu(ownerMenu, { ownerMenu = false }) {
                    library.characters.forEach { character ->
                        androidx.compose.material3.DropdownMenuItem({ Text(character.name) }, {
                            ownerMenu = false
                            onSelect(character.id)
                        })
                    }
                }
            }
            Button({ editId = "" }) { Text("添加记忆") }
        }
        Text("角色记忆仅在该角色的各个会话和剧情分支中共享。", Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (memories.isEmpty()) {
            EmptyPanel("▤", "此角色还没有记忆", "可以记录人物关系、重要事件和长期偏好。")
        } else {
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(memories, key = { it.id }) { memory ->
                    Surface(modifier = Modifier.animateItem(), shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            val labels = listOfNotNull(memory.category.takeIf { it.isNotBlank() }, "待确认".takeIf { memory.pending })
                            if (labels.isNotEmpty()) Text(labels.joinToString(" · "), color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelLarge)
                            Text(memory.text, style = MaterialTheme.typography.bodyLarge)
                            Text(listOfNotNull(memory.source.takeIf { it.isNotBlank() }, displayDate(memory.updated)).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton({ editId = memory.id }) { Text("编辑") }
                                if (memory.pending) TextButton({ onSave(memory.copy(pending = false, updated = now())) }) { Text("确认记忆") }
                                TextButton({ deleteId = memory.id }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
        }
    }
    val target = memories.find { it.id == editId }
    if (editId == "" || target != null) {
        var text by rememberSaveable(owner.id, editId) { mutableStateOf(target?.text.orEmpty()) }
        var category by rememberSaveable(owner.id, editId) { mutableStateOf(target?.category.orEmpty()) }
        AlertDialog(onDismissRequest = { editId = null }, title = { Text(if (target == null) "添加记忆" else "编辑记忆") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(text, { text = it }, label = { Text("记忆内容") }, minLines = 3, maxLines = 7)
                    OutlinedTextField(category, { category = it }, label = { Text("分类（可选）") }, singleLine = true)
                }
            }, confirmButton = {
                Button(enabled = text.isNotBlank(), onClick = {
                    val memory = target?.copy(text = text.trim(), category = category.trim(), updated = now())
                        ?: CharacterMemory(characterId = owner.id, text = text.trim(), category = category.trim(), source = "手动添加")
                    if (onSave(memory)) editId = null
                }) { Text("保存") }
            }, dismissButton = { TextButton({ editId = null }) { Text("取消") } })
    }
    memories.find { it.id == deleteId }?.let { memory ->
        ConfirmAction("删除记忆？", "此记忆将从「${owner.name}」的所有会话和剧情分支中移除。", "删除", { deleteId = null }) {
            deleteId = null
            onDelete(memory.id)
        }
    }
}

internal fun Conversation.displayTitle(): String = title.ifBlank { "未命名会话" }

internal fun displayDate(timestamp: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.SIMPLIFIED_CHINESE).format(Date(timestamp))
