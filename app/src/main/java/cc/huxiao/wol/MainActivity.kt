package cc.huxiao.wol

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cc.huxiao.wol.ui.HomeState
import cc.huxiao.wol.ui.Level
import cc.huxiao.wol.ui.Link
import cc.huxiao.wol.ui.LogEntry
import cc.huxiao.wol.ui.WakeActions
import cc.huxiao.wol.ui.WakeApp
import cc.huxiao.wol.ui.WakeChannel
import cc.huxiao.wol.ui.WakeConfig
import cc.huxiao.wol.ui.WakeState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val exec = Executors.newSingleThreadExecutor()
    private var config by mutableStateOf(WakeConfig())
    private var home by mutableStateOf(HomeState())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        config = WakeLogic.load(this)
        log("就绪。远程使用请先打开手机 Tailscale。")
        setContent {
            WakeApp(config, home, WakeActions(
                wake = { ch -> wake(ch) },
                probe = { probeOnly() },
                save = { c ->
                    config = c
                    WakeLogic.save(this, c)
                    log("配置已保存，密码已加密存本地。", Level.Ok)
                }
            ))
        }
    }

    private fun log(msg: String, level: Level = when {
        msg.contains("✓") || msg.contains("成功") || msg.contains("已发") || msg.contains("已保存") -> Level.Ok
        msg.contains("失败") || msg.contains("未响应") || msg.contains("需要") -> Level.Error
        else -> Level.Info
    }) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        runOnUiThread { home = home.copy(logs = (home.logs + LogEntry(time, msg, level)).takeLast(100)) }
    }

    private fun wake(channel: WakeChannel) {
        val c = config
        if (c.mac.isBlank()) { log("请先在配置管理填写 PC MAC。", Level.Error); return }
        home = home.copy(wake = WakeState.Waking, path = channel,
            openWrt = Link.Checking, pc = if (c.ip.isBlank()) home.pc else Link.Checking)
        exec.execute {
            var ok = false
            try {
                when (channel) {
                    WakeChannel.Auto -> { WakeLogic.wakeLan(c, ::log); ok = WakeLogic.wakeTunnel(c, ::log) }
                    WakeChannel.Tunnel -> ok = WakeLogic.wakeTunnel(c, ::log)
                    WakeChannel.Lan -> { WakeLogic.wakeLan(c, ::log); ok = true }
                }
            } catch (e: Exception) {
                log("失败：${e.message}", Level.Error)
            }
            val reachable = WakeLogic.openWrtReachable(c)
            val online = WakeLogic.probe(c, ::log)
            runOnUiThread {
                home = home.copy(
                    wake = if (ok || online == true) WakeState.Success else WakeState.Failed,
                    openWrt = if (reachable) Link.Ok else Link.Fail,
                    tailscale = if (reachable) Link.Ok else home.tailscale,
                    pc = when (online) { true -> Link.Ok; false -> Link.Fail; null -> home.pc },
                    lastResult = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date()) +
                        if (ok) " 已触发" else " 未确认"
                )
            }
        }
    }

    private fun probeOnly() {
        val c = config
        home = home.copy(openWrt = Link.Checking,
            pc = if (c.ip.isBlank()) home.pc else Link.Checking)
        exec.execute {
            val reachable = WakeLogic.openWrtReachable(c)
            log(if (reachable) "OpenWrt 可达 ✓ ${c.host}" else "OpenWrt 不可达（确认 Tailscale 已开）",
                if (reachable) Level.Ok else Level.Error)
            val online = WakeLogic.probe(c, ::log)
            runOnUiThread {
                home = home.copy(
                    openWrt = if (reachable) Link.Ok else Link.Fail,
                    tailscale = if (reachable) Link.Ok else Link.Fail,
                    pc = when (online) { true -> Link.Ok; false -> Link.Fail; null -> home.pc }
                )
            }
        }
    }
}
