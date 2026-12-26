package cc.huxiao.wol

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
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
        enableEdgeToEdge() // let Compose receive real WindowInsets (status/nav/cutout)
        config = WakeLogic.load(this)
        WakeLogic.init(this)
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

    @Volatile private var wakeGen = 0 // generation counter: a new wake click cancels the old polling loop

    private fun wake(channel: WakeChannel) {
        val c = config
        if (c.mac.isBlank()) { log("请先在配置管理填写 PC MAC。", Level.Error); return }
        wakeGen++
        val gen = wakeGen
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
            if (ok && c.ip.isNotBlank()) {
                // Wake packet was sent — poll until the PC really comes up (or timeout).
                val result = pollUntilOnline(gen, c.ip, ::log)
                if (wakeGen != gen) return@execute // superseded by a newer click
                val reachable = WakeLogic.openWrtReachable(c, ::log)
                runOnUiThread {
                    home = home.copy(
                        wake = if (result == true) WakeState.Success else WakeState.Failed,
                        openWrt = if (reachable) Link.Ok else Link.Fail,
                        tailscale = if (reachable) Link.Ok else home.tailscale,
                        pc = when (result) { true -> Link.Ok; false -> Link.Fail; null -> Link.Unknown },
                        lastResult = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date()) +
                            if (result == true) " 已上线" else " 超时未上线"
                    )
                }
            } else {
                val reachable = WakeLogic.openWrtReachable(c, ::log)
                val online = WakeLogic.probe(c, ::log)
                runOnUiThread {
                    home = home.copy(
                        wake = if (ok || online == true) WakeState.Success else WakeState.Failed,
                        openWrt = if (reachable) Link.Ok else Link.Fail,
                        tailscale = if (reachable) Link.Ok else home.tailscale,
                        pc = when (online) { true -> Link.Ok; false -> Link.Fail; null -> Link.Unknown },
                        lastResult = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date()) +
                            if (ok) " 已触发" else " 未确认"
                    )
                }
            }
        }
    }

    /**
     * Post-wake polling: up to 3 minutes, every 5 seconds, using the same
     * anti-false-positive single-round TCP verification. Returns as soon as the
     * PC is confirmed online; cancelled immediately when a newer wake starts
     * (wakeGen check — never stacks multiple loops, never blocks the UI thread).
     */
    private fun pollUntilOnline(gen: Int, ip: String, log: (String) -> Unit): Boolean? {
        val start = System.currentTimeMillis()
        val deadline = start + 180_000
        log("唤醒包已发出，开始轮询 PC 上线状态（最长 3 分钟，每 5 秒一次）…")
        while (System.currentTimeMillis() < deadline) {
            if (wakeGen != gen) { log("检测到新的唤醒请求，本轮轮询已取消。"); return null }
            val r = WakeLogic.probeQuick(ip, log)
            if (r == true) return true
            val waited = (System.currentTimeMillis() - start) / 1000
            runOnUiThread {
                home = home.copy(lastResult = "唤醒中/等待 PC 上线…（已等待 ${waited} 秒）")
            }
            try { Thread.sleep(5000) } catch (e: InterruptedException) { return null }
        }
        log("唤醒超时：已等待 180 秒仍未检测到 PC 上线。可能原因：PC 开机较慢（继续手动探测确认）/" +
            "BIOS 或网卡 Wake-on-LAN 未开启 / 魔术包未送达。", Level.Error)
        return false
    }

    private fun probeOnly() {
        val c = config
        home = home.copy(openWrt = Link.Checking,
            pc = if (c.ip.isBlank()) home.pc else Link.Checking)
        exec.execute {
            val reachable = WakeLogic.openWrtReachable(c, ::log)
            log(if (reachable) "OpenWrt 可达 ✓ ${c.host}" else "OpenWrt 不可达（确认 Tailscale 已开）",
                if (reachable) Level.Ok else Level.Error)
            val online = WakeLogic.probe(c, ::log)
            runOnUiThread {
                home = home.copy(
                    openWrt = if (reachable) Link.Ok else Link.Fail,
                    tailscale = if (reachable) Link.Ok else Link.Fail,
                    pc = when (online) { true -> Link.Ok; false -> Link.Fail; null -> Link.Unknown }
                )
            }
        }
    }
}
