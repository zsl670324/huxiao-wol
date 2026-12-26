package cc.huxiao.wol.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.huxiao.wol.R
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import kotlin.math.PI
import kotlin.math.sin

// 状态全部由业务层传入；默认“未检测”，界面不自行假定连接成功
enum class Link { Unknown, Checking, Ok, Fail }
enum class WakeState { Ready, Waking, Success, Failed, Unavailable }
enum class WakeChannel(val label: String) { Auto("隧道优先"), Tunnel("隧道唤醒"), Lan("局域网直发") }
enum class Level { Info, Ok, Error }
data class LogEntry(val time: String, val message: String, val level: Level = Level.Info, val hint: String? = null)
data class WakeConfig(
    val host: String = "", val user: String = "", val password: String = "",
    val pcName: String = "", val mac: String = "", val ip: String = "",
    val channel: WakeChannel = WakeChannel.Auto
)
data class HomeState(
    val tailscale: Link = Link.Unknown, val openWrt: Link = Link.Unknown, val pc: Link = Link.Unknown,
    val wake: WakeState = WakeState.Ready, val path: WakeChannel? = null,
    val lastResult: String? = null, val logs: List<LogEntry> = emptyList()
)
data class WakeActions(
    val wake: (WakeChannel) -> Unit = {}, val probe: () -> Unit = {}, val save: (WakeConfig) -> Unit = {}
)

internal val Orange = Color(0xFFFF9A1F)
internal val Cyan = Color(0xFF22D3EE)
internal val Blue = Color(0xFF3B86FF)
internal val Red = Color(0xFFFF5A5F)
private val Gray = Color(0xFF8A94A8)

internal data class Palette(
    val top: Color, val bottom: Color, val card: Color, val edge: Color,
    val text: Color, val sub: Color, val ok: Color
)
private val Dark = Palette(Color(0xFF031233), Color(0xFF051B48), Color(0x550E3A7A), Color(0x664C8DFF),
    Color.White, Color(0xFFA9BCE0), Color(0xFF34E27A))
private val Light = Palette(Color(0xFFEDF4FF), Color(0xFFD3E3FF), Color(0x99FFFFFF), Color(0x402F6FE0),
    Color(0xFF0A1E45), Color(0xFF4A5C80), Color(0xFF087F43))
internal val LocalP = staticCompositionLocalOf { Dark }

@Composable
internal fun Modifier.glass(backdrop: Backdrop): Modifier {
    val p = LocalP.current
    val shape = RoundedCornerShape(20.dp)
    return drawBackdrop(
        backdrop = backdrop, shape = { shape },
        effects = { vibrancy(); blur(6.dp.toPx()); lens(12.dp.toPx(), 24.dp.toPx()) },
        onDrawSurface = { drawRect(p.card) }
    ).border(1.dp, p.edge, shape).clip(shape)
}

@Composable
internal fun Txt(text: String, size: Int = 14, color: Color = LocalP.current.text, bold: Boolean = false, modifier: Modifier = Modifier) =
    Text(text, modifier, color = color, fontSize = size.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)

@Composable
internal fun Page(content: @Composable ColumnScope.() -> Unit) = Column(
    // safeDrawing = statusBars + navigationBars (gesture nav included) + displayCutout
    // + IME, unioned correctly — no hardcoded bar heights, consistent on every page.
    Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        .verticalScroll(rememberScrollState()).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp), content = content
)

@Composable
fun WakeApp(config: WakeConfig, state: HomeState, actions: WakeActions) {
    var settings by rememberSaveable { mutableStateOf(false) }
    val dark = isSystemInDarkTheme()
    val p = if (dark) Dark else Light
    val backdrop = rememberLayerBackdrop()
    MaterialTheme(if (dark) darkColorScheme(primary = Orange) else lightColorScheme(primary = Orange)) {
        CompositionLocalProvider(LocalP provides p) {
            Box(Modifier.fillMaxSize()) {
                Canvas(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
                    drawRect(Brush.verticalGradient(listOf(p.top, p.bottom)))
                    listOf(.16f, .92f).forEach { y ->
                        val line = Path().apply {
                            moveTo(0f, size.height * (y + .04f))
                            cubicTo(size.width * .35f, size.height * (y + .07f), size.width * .65f,
                                size.height * (y - .01f), size.width, size.height * (y - .06f))
                        }
                        listOf(36f to .05f, 14f to .12f, 2f to .7f).forEach { (w, a) ->
                            drawPath(line, Blue.copy(alpha = a), style = Stroke(w.dp.toPx()))
                        }
                    }
                }
                BackHandler(settings) { settings = false }
                if (settings) SettingsScreen(backdrop, config, state.tailscale, actions.save) { settings = false }
                else Home(backdrop, config, state, actions) { settings = true }
            }
        }
    }
}

internal fun Link.text(ok: String, fail: String) = when (this) {
    Link.Unknown -> "未检测"; Link.Checking -> "检测中"; Link.Ok -> ok; Link.Fail -> fail
}
@Composable
internal fun Link.color() = when (this) { Link.Ok -> LocalP.current.ok; Link.Fail -> Orange; else -> Gray }

@Composable
private fun Home(b: Backdrop, c: WakeConfig, s: HomeState, a: WakeActions, openSettings: () -> Unit) = Page {
    val p = LocalP.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.logo_tiger), null, Modifier.size(60.dp))
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Txt("一键唤醒", 24, bold = true)
            Txt("远程唤醒 PC · 隧道优先", 12, p.sub)
        }
        Txt("● " + s.tailscale.text("隧道已连接", "隧道未连接"), 12, s.tailscale.color(),
            modifier = Modifier.glass(b).padding(12.dp, 8.dp))
    }

    Column(Modifier.fillMaxWidth().glass(b).padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val cell = Modifier.weight(1f)
            Node(Icons.Outlined.Smartphone, "手机", "本机", Blue, cell)
            Arrow()
            Node(Icons.Outlined.VpnLock, "Tailscale", s.tailscale.text("已连接", "未连接"), s.tailscale.color(), cell)
            Arrow()
            Node(Icons.Outlined.Router, "OpenWrt", s.openWrt.text("可达", "不可达"), s.openWrt.color(), cell)
            Arrow()
            Node(Icons.Outlined.DesktopWindows, "PC", s.pc.text("在线", "离线"), s.pc.color(), cell)
        }
        Spacer(Modifier.height(10.dp))
        val ready = s.tailscale == Link.Ok && s.openWrt == Link.Ok
        Txt("当前路径：${(s.path ?: c.channel).label}" + if (ready) " · 隧道路径可用" else "", 13,
            if (ready) p.ok else p.sub)
    }

    BoxWithConstraints(Modifier.fillMaxWidth().glass(b).padding(16.dp)) {
        val stacked = maxWidth < 310.dp || LocalDensity.current.fontScale > 1.15f
        val info: @Composable (Modifier) -> Unit = { m ->
            Column(m, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PcArt()
                Txt(c.pcName, 22, bold = true)
                Txt("MAC  ${c.mac.ifBlank { "未设置" }}", 12, p.sub)
                Txt("IP     ${c.ip.ifBlank { "未设置" }}", 12, p.sub)
                Txt("● " + s.pc.text("在线", "离线 · 待唤醒"), 13, s.pc.color())
                s.lastResult?.let { Txt("上次唤醒：$it", 12, p.sub) }
            }
        }
        val button = @Composable { WakeButton(s.wake) { a.wake(c.channel) } }
        if (stacked) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            info(Modifier.fillMaxWidth()); button()
        } else Row(verticalAlignment = Alignment.CenterVertically) {
            info(Modifier.weight(1f)); button()
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Action(b, "隧道唤醒", Icons.Outlined.Bolt, Blue) { a.wake(WakeChannel.Tunnel) }
        Action(b, "局域网直发", Icons.Outlined.Lan, Cyan) { a.wake(WakeChannel.Lan) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Action(b, "探测在线", Icons.Outlined.Search, Cyan, a.probe)
        Action(b, "配置管理", Icons.Outlined.Settings, Color(0xFFA78BFA), openSettings)
    }

    var open by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().glass(b).clickable { open = !open }.padding(16.dp).animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row {
            Txt("日志", 14, bold = true, modifier = Modifier.weight(1f))
            Txt(if (open) "收起" else "展开", 13, p.sub)
        }
        if (s.logs.isEmpty()) Txt("● 就绪 · 等待唤醒指令", 13, p.sub)
        (if (open) s.logs.asReversed() else s.logs.takeLast(1)).forEach { e ->
            Column {
                Txt("${e.time}  ${e.message}", 13,
                    when (e.level) { Level.Ok -> p.ok; Level.Error -> Red; Level.Info -> p.text })
                e.hint?.let { Txt("建议：$it", 12, p.sub) }
            }
        }
    }
}

@Composable
private fun Node(icon: ImageVector, name: String, status: String, color: Color, modifier: Modifier) =
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(30.dp), tint = color)
        Txt(name, 11, bold = true)
        Txt(status, 10, color)
    }

@Composable
private fun Arrow() = Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(14.dp), tint = Cyan)

@Composable
private fun PcArt() = Canvas(Modifier.size(128.dp, 80.dp)) {
    val u = size.width / 128f
    fun box(x: Float, y: Float, w: Float, h: Float, brush: Brush) =
        drawRoundRect(brush, Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(4 * u))
    val frame = SolidColor(Color(0xFF3A4A6B))
    box(98f, 2f, 28f, 75f, frame)
    box(0f, 4f, 92f, 58f, frame)
    box(4f, 8f, 84f, 50f, Brush.linearGradient(listOf(Color(0xFF0B3A9E), Color(0xFF37A6FF))))
    box(40f, 60f, 12f, 13f, frame)
    box(26f, 71f, 40f, 6f, frame)
    drawCircle(Cyan, 3 * u, Offset(112 * u, 52 * u))
}

@Composable
private fun WakeButton(state: WakeState, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val color = when (state) {
        WakeState.Ready, WakeState.Waking -> Orange   // 就绪色如需蓝色改为 Blue
        WakeState.Success -> LocalP.current.ok
        WakeState.Failed -> Red
        WakeState.Unavailable -> Gray
    }
    val t = rememberInfiniteTransition(label = "wake")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "t")
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(148.dp).clip(CircleShape)
                .clickable(enabled = state != WakeState.Waking && state != WakeState.Unavailable) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress); onClick()
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val r = size.minDimension * .36f
                val glow = if (state == WakeState.Ready) .45f + .2f * sin(t.value * 2 * PI).toFloat() else .5f
                drawCircle(Brush.radialGradient(.6f to color.copy(alpha = glow), 1f to Color.Transparent,
                    radius = size.minDimension / 2))
                drawCircle(Color(0xFF111A30), r)
                drawCircle(color, r, style = Stroke(5.dp.toPx()))
                if (state == WakeState.Waking) drawArc(
                    Color.White, t.value * 360f, 90f, false, center - Offset(r, r), Size(2 * r, 2 * r),
                    style = Stroke(5.dp.toPx(), cap = StrokeCap.Round)
                )
            }
            Icon(Icons.Rounded.PowerSettingsNew, "一键唤醒 PC", Modifier.size(56.dp), tint = color)
        }
        Txt(when (state) {
            WakeState.Ready -> "一键唤醒 PC"; WakeState.Waking -> "正在唤醒…"
            WakeState.Success -> "唤醒成功"; WakeState.Failed -> "失败，点按重试"
            WakeState.Unavailable -> "请先完成配置"
        }, 15, bold = true)
    }
}

@Composable
private fun RowScope.Action(b: Backdrop, text: String, icon: ImageVector, tint: Color, onClick: () -> Unit) =
    Row(
        Modifier.weight(1f).glass(b).clickable(onClick = onClick).heightIn(min = 64.dp).padding(14.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = tint)
        Spacer(Modifier.width(8.dp))
        Txt(text, 15, bold = true)
    }

@Preview
@Composable
private fun HomePreview() = WakeApp(WakeConfig(), HomeState(), WakeActions())
