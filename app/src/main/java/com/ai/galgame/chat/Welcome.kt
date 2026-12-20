package com.ai.galgame.chat

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** 欢迎界面的查看状态。独立于资料库，使用 SharedPreferences 记录，备份恢复也不会影响它。 */
internal object WelcomeStore {
    private const val Preferences = "ai-chat-prefs"
    private const val SeenKey = "welcome_seen"

    fun seen(context: Context): Boolean =
        context.getSharedPreferences(Preferences, Context.MODE_PRIVATE).getBoolean(SeenKey, false)

    fun markSeen(context: Context) {
        context.getSharedPreferences(Preferences, Context.MODE_PRIVATE).edit().putBoolean(SeenKey, true).apply()
    }
}

/** 首次进入时的欢迎界面：欢迎文案 + 「开始使用」按钮。 */
@Composable
internal fun WelcomeScreen(onStart: () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val interaction = remember { MutableInteractionSource() }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        AmbientBackdrop(Modifier.fillMaxSize())
        Column(
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            AnimatedVisibility(
                visible = shown,
                enter = fadeIn(tween(Motion.Medium)) + scaleIn(tween(Motion.Long), initialScale = 0.8f)
            ) {
                IdentityMark("叙", 84)
            }
            Spacer(Modifier.height(24.dp))
            AnimatedVisibility(
                visible = shown,
                enter = fadeIn(tween(Motion.Medium, delayMillis = 90)) +
                    slideInVertically(tween(Motion.Long, delayMillis = 90)) { it / 5 }
            ) {
                Text(
                    "欢迎来到叙间",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(12.dp))
            AnimatedVisibility(
                visible = shown,
                enter = fadeIn(tween(Motion.Medium, delayMillis = 170)) +
                    slideInVertically(tween(Motion.Long, delayMillis = 170)) { it / 5 }
            ) {
                Text(
                    "与 AI 角色开启一段故事。\n创建角色、自由对话，记忆与剧情都保存在本机。",
                    modifier = Modifier.widthIn(max = 420.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(36.dp))
            AnimatedVisibility(
                visible = shown,
                enter = fadeIn(tween(Motion.Medium, delayMillis = 260)) +
                    slideInVertically(tween(Motion.Long, delayMillis = 260)) { it / 5 }
            ) {
                Button(
                    onClick = onStart,
                    modifier = Modifier.pressScale(interaction),
                    interactionSource = interaction,
                    contentPadding = PaddingValues(horizontal = 32.dp, vertical = 12.dp)
                ) {
                    Text("开始使用", style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}
