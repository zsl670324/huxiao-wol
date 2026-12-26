package cc.huxiao.wol.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.alpha
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop

@Composable
internal fun SettingsScreen(
    b: Backdrop, config: WakeConfig, tailscale: Link,
    onSave: (WakeConfig) -> Unit, onBack: () -> Unit
) = Page {
    val p = LocalP.current
    val context = LocalContext.current
    var c by remember(config) { mutableStateOf(config) }
    var show by remember { mutableStateOf(false) }
    val macOk = Regex("([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}").matches(c.mac)

    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = p.text) }
        Txt("配置管理", 22, bold = true)
    }
    Group(b, "OpenWrt 连接设置") {
        Field("地址", c.host) { c = c.copy(host = it) }
        Field("账号", c.user) { c = c.copy(user = it) }
        Field("密码", c.password, secret = !show) { c = c.copy(password = it) }
        Txt(if (show) "隐藏密码" else "显示密码", 13, Orange, modifier = Modifier.clickable { show = !show }.padding(vertical = 8.dp))
    }
    Group(b, "PC 设备设置") {
        Field("设备名称", c.pcName) { c = c.copy(pcName = it) }
        Field("MAC 地址", c.mac, error = if (c.mac.isNotEmpty() && !macOk) "格式应为 AA:BB:CC:DD:EE:FF" else null) { c = c.copy(mac = it.trim()) }
        Field("IP 地址（可选，用于在线探测）", c.ip) { c = c.copy(ip = it.trim()) }
    }
    Group(b, "Tailscale 状态") {
        Txt("● " + tailscale.text("已连接", "未连接"), color = tailscale.color())
        Txt("远程唤醒前请先在手机上打开 Tailscale", 12, p.sub)
    }
    Group(b, "唤醒方式设置") {
        WakeChannel.entries.forEach {
            Row(
                Modifier.fillMaxWidth().selectable(c.channel == it) { c = c.copy(channel = it) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(c.channel == it, onClick = null, modifier = Modifier.padding(8.dp))
                Txt(it.label)
            }
        }
    }
    Group(b, "安全与本地加密") { Txt("密码加密保存在本机，不在首页显示，不写入日志。", 13, p.sub) }
    Group(b, "关于与在线更新") {
        val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
        val scope = rememberCoroutineScope()
        var uState by remember { mutableStateOf("idle") } // idle/checking/uptodate/ready
        var uMsg by remember { mutableStateOf("") }
        var uLatest by remember { mutableStateOf("") }
        var uLog by remember { mutableStateOf("") }
        var uProg by remember { mutableStateOf(0) }
        var uApk by remember { mutableStateOf<java.io.File?>(null) }
        Txt("当前版本  $version", 13, p.sub)
        val busy = uState == "checking" || uState == "downloading"
        Button(onClick = {
            scope.launch(Dispatchers.IO) {
                try {
                    uState = "checking"; uMsg = ""; uProg = 0
                    val info = cc.huxiao.wol.UpdateManager.check { uLog = it }
                    uLatest = info.version
                    if (!cc.huxiao.wol.UpdateManager.isNewer(info.version, version)) {
                        uState = "uptodate"; uMsg = "已是最新版本（最新 ${info.version}）"
                    } else {
                        uMsg = "发现新版本 ${info.version}\n" + info.changelog.take(300)
                        uState = "downloading"
                        val f = cc.huxiao.wol.UpdateManager.download(context, info, { uProg = it }, { uLog = it })
                        uApk = f; uState = "ready"
                        uMsg = "新版本 ${info.version} 已下载完成，点击下方按钮安装"
                    }
                } catch (e: Exception) {
                    uState = "idle"; uMsg = e.message ?: "检查更新失败"
                }
            }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "检查中/下载中…" else "检查更新（GitHub Releases）")
        }
        if (uLatest.isNotEmpty()) Txt("最新版本  $uLatest", 12, p.sub)
        if (uState == "downloading" && uProg > 0) {
            LinearProgressIndicator(progress = { uProg / 100f }, modifier = Modifier.fillMaxWidth())
            Txt("下载进度 $uProg%", 12, p.sub)
        }
        if (uMsg.isNotEmpty()) Txt(uMsg, 12, if (uState == "idle" && uMsg.contains("失败")) Red else p.text)
        if (uLog.isNotEmpty()) Txt(uLog, 11, p.sub)
        if (uState == "ready" && uApk != null) {
            Button(onClick = { cc.huxiao.wol.UpdateManager.install(context, uApk!!) },
                modifier = Modifier.fillMaxWidth()) { Text("安装新版本") }
            Txt("若系统提示未知来源，请允许「来自此来源的应用」后重试。", 11, Orange)
        }
    }
    Button(
        onClick = { onSave(c); onBack() }, enabled = macOk,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    ) { Text("保存配置") }
}

@Composable
private fun Group(b: Backdrop, title: String, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().glass(b).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Txt(title, 15, bold = true)
        content()
    }

@Composable
private fun Field(label: String, value: String, secret: Boolean = false, error: String? = null, onChange: (String) -> Unit) {
    val p = LocalP.current
    Column {
        Txt(label, 12, p.sub)
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = TextStyle(color = p.text, fontSize = 16.sp), cursorBrush = SolidColor(Orange),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                .background(p.sub.copy(alpha = .14f), RoundedCornerShape(12.dp)).padding(14.dp)
        )
        error?.let { Txt(it, 12, Red) }
    }
}
