package com.ai.galgame.chat

import android.os.Build
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ExperimentalGraphicsApi
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toIntSize

/**
 * MD3 动效与模糊效果的基础设施。
 *
 * - [Motion]：统一的时长与缓动曲线。
 * - [AmbientBackdrop]：随主题变化的柔光背景（径向渐变 + 缓慢漂移）。
 * - [BackdropState] / [backdropSource] / [backdropBlur] / [GlassSurface]：
 *   真实的背景模糊（Android 12 及以上使用 RenderEffect，较低版本自动降级为半透明纯色）。
 * - [pressScale]：按压回弹。
 */

/** 统一的动效参数，避免各页面各写一套时长。 */
internal object Motion {
    const val Short = 150
    const val Medium = 260
    const val Long = 420

    fun <T> emphasized(durationMillis: Int = Medium): FiniteAnimationSpec<T> =
        tween(durationMillis = durationMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)

    fun <T> quick(): FiniteAnimationSpec<T> = tween(durationMillis = Short)

    fun <T> springy(): FiniteAnimationSpec<T> =
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)
}

/** 记录节点在根坐标系中的位置，供背景模糊计算偏移。 */
private class Origin(var value: Offset = Offset.Zero)

/** 背景模糊的共享状态：source 负责把内容录进图层，consumer 负责模糊后绘制。 */
@OptIn(ExperimentalGraphicsApi::class)
internal class BackdropState(val layer: GraphicsLayer?) {
    /** source 的根坐标位置。 */
    var origin: Offset = Offset.Zero

    /** 正在录制 source 时为 true，用于阻断 consumer 的递归绘制。 */
    var recording: Boolean = false

    val supported: Boolean get() = layer != null
}

@OptIn(ExperimentalGraphicsApi::class)
@Composable
internal fun rememberBackdrop(): BackdropState {
    val layer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) rememberGraphicsLayer() else null
    return remember(layer) { BackdropState(layer) }
}

/**
 * 把当前节点的内容录制到共享图层，自身显示的也是该图层，
 * 因此不会产生额外的内容重绘，只是多一次离屏合成。
 */
@OptIn(ExperimentalGraphicsApi::class)
internal fun Modifier.backdropSource(state: BackdropState): Modifier = composed {
    val layer = state.layer ?: return@composed Modifier
    val origin = remember { Origin() }
    this
        .onGloballyPositioned { origin.value = it.positionInRoot() }
        .drawWithContent {
            state.origin = origin.value
            if (state.recording) {
                drawContent()
                return@drawWithContent
            }
            state.recording = true
            try {
                layer.record(this, layoutDirection, size.toIntSize()) { this@drawWithContent.drawContent() }
                drawLayer(layer)
            } finally {
                state.recording = false
            }
        }
}

/**
 * 在当前节点背后绘制一层模糊后的 source 内容。
 * 模糊后的结果单独录到输出图层，renderEffect 才能在真正绘制时生效。
 */
@OptIn(ExperimentalGraphicsApi::class)
internal fun Modifier.backdropBlur(state: BackdropState, radius: Dp): Modifier = composed {
    val source = state.layer ?: return@composed Modifier
    val output = rememberGraphicsLayer()
    val origin = remember { Origin() }
    val density = LocalDensity.current
    this
        .onGloballyPositioned { origin.value = it.positionInRoot() }
        .drawBehind {
            if (state.recording) return@drawBehind
            val px = with(density) { radius.toPx() }
            output.renderEffect = BlurEffect(px, px, TileMode.Clamp)
            output.record(this, layoutDirection, size.toIntSize()) {
                translate(origin.value.x - state.origin.x, origin.value.y - state.origin.y) {
                    drawLayer(source)
                }
            }
            drawLayer(output)
        }
}

/** 毛玻璃容器：模糊背景 + 半透明色调 + 细描边。 */
@Composable
internal fun GlassSurface(
    backdrop: BackdropState,
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    tint: Color = MaterialTheme.colorScheme.surface.copy(alpha = 0.56f),
    blur: Dp = 28.dp,
    border: Boolean = true,
    content: @Composable () -> Unit
) {
    Box(
        modifier
            .clip(shape)
            .backdropBlur(backdrop, blur)
            .background(tint)
            .then(
                if (border) Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.32f), shape)
                else Modifier
            )
    ) {
        content()
    }
}

/** 主题色柔光背景，缓慢漂移。 */
@Composable
internal fun AmbientBackdrop(modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    // OLED 纯黑：背景已是纯黑，跳过柔光，保证背景像素完全不发光。
    if (scheme.background == Color.Black) return
    val transition = rememberInfiniteTransition(label = "ambient")
    val drift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(16000, easing = LinearEasing), RepeatMode.Reverse),
        label = "drift"
    )
    val drift2 by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(23000, easing = LinearEasing), RepeatMode.Reverse),
        label = "drift2"
    )
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        fun orb(center: Offset, radius: Float, color: Color) {
            drawCircle(
                brush = Brush.radialGradient(listOf(color, Color.Transparent), center, radius),
                radius = radius,
                center = center
            )
        }
        orb(Offset(w * (0.16f + 0.12f * drift), h * (0.10f + 0.06f * drift2)), w * 0.78f, scheme.primary.copy(alpha = 0.16f))
        orb(Offset(w * (0.88f - 0.14f * drift2), h * (0.34f + 0.10f * drift)), w * 0.68f, scheme.secondary.copy(alpha = 0.15f))
        orb(Offset(w * (0.30f + 0.18f * drift2), h * (0.90f - 0.08f * drift)), w * 0.82f, scheme.tertiary.copy(alpha = 0.14f))
    }
}

/** 按压时轻微缩小并回弹。 */
internal fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.93f
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "pressScale"
    )
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
