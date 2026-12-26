package cc.huxiao.wol

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import cc.huxiao.wol.ui.WakeChannel
import cc.huxiao.wol.ui.WakeConfig
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Wake logic ported 1:1 from v1.1 MainActivity.java (device-tested). UI-only change in v1.2.
object WakeLogic {
    fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences("wol", Context.MODE_PRIVATE)

    fun load(ctx: Context): WakeConfig {
        val sp = prefs(ctx)
        return WakeConfig(
            host = sp.getString("addr", "") ?: "",
            user = sp.getString("user", "") ?: "",
            password = decrypt(sp.getString("pass_enc", "") ?: ""),
            pcName = sp.getString("pcname", "") ?: "",
            mac = sp.getString("mac", "") ?: "",
            ip = sp.getString("pcip", "") ?: "",
            channel = runCatching { WakeChannel.valueOf(sp.getString("channel", "Auto") ?: "Auto") }
                .getOrDefault(WakeChannel.Auto)
        )
    }

    fun save(ctx: Context, c: WakeConfig) {
        prefs(ctx).edit()
            .putString("addr", c.host.trim())
            .putString("user", c.user.trim())
            .putString("pcname", c.pcName.trim())
            .putString("mac", c.mac.trim())
            .putString("pcip", c.ip.trim())
            .putString("channel", c.channel.name)
            .putString("pass_enc", encrypt(c.password))
            .apply()
    }

    // ---- LAN magic packet ----
    fun wakeLan(c: WakeConfig, log: (String) -> Unit) {
        try {
            val mac = parseMac(c.mac)
            val pkt = ByteArray(102)
            for (i in 0 until 6) pkt[i] = 0xFF.toByte()
            for (i in 0 until 16) System.arraycopy(mac, 0, pkt, 6 + i * 6, 6)
            val targets = linkedSetOf("255.255.255.255")
            try {
                val nis = NetworkInterface.getNetworkInterfaces()
                while (nis.hasMoreElements()) {
                    for (ia in nis.nextElement().interfaceAddresses)
                        ia.broadcast?.let { targets.add(it.hostAddress) }
                }
            } catch (ignored: Exception) {}
            val a = c.host.trim()
            if (a.matches(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+")))
                targets.add(a.substring(0, a.lastIndexOf('.')) + ".255")
            val s = DatagramSocket(); s.broadcast = true
            for (t in targets) for (port in intArrayOf(9, 7))
                repeat(3) { s.send(DatagramPacket(pkt, pkt.size, InetAddress.getByName(t), port)) }
            s.close()
            log("局域网魔术包已发 → $targets")
        } catch (e: Exception) {
            log("局域网直发失败：${e.message}（不在家时正常，靠隧道）")
        }
    }

    // ---- Tunnel: Tailscale -> OpenWrt LuCI ----
    /** Returns true when a wake was confirmed triggered. */
    fun wakeTunnel(c: WakeConfig, log: (String) -> Unit): Boolean {
        val addr = c.host.trim(); val user = c.user.trim()
        val pass = c.password; val mac = c.mac.trim()
        if (pass.isEmpty()) { log("隧道唤醒需要 OpenWrt 密码，请在配置管理填写后保存。"); return false }
        log("隧道模式：经 Tailscale 访问 http://$addr …（连不上请确认手机 Tailscale 已开、子网路由已批准）")
        // 1) ubus session login + etherwake
        try {
            val login = http(addr, "/ubus", "POST",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"call\",\"params\":[\"00000000000000000000000000000000\",\"session\",\"login\",{\"username\":\"${esc(user)}\",\"password\":\"${esc(pass)}\"}]}",
                null, "application/json")
            val m = Regex("\"ubus_rpc_session\"\\s*:\\s*\"([^\"]+)\"").find(login.body)
            if (m != null) {
                val sess = m.groupValues[1]
                log("OpenWrt 登录成功（ubus session）。")
                for (iface in arrayOf("br-lan", "lan")) {
                    val r = http(addr, "/ubus", "POST",
                        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"call\",\"params\":[\"$sess\",\"file\",\"exec\",{\"command\":\"etherwake\",\"params\":[\"-i\",\"$iface\",\"$mac\"]}]}",
                        null, "application/json").body
                    log("etherwake -i $iface → ${trim(r)}")
                    if (r.contains("\"code\":0") || r.contains("\"code\": 0")) { log("隧道唤醒已触发 ✓"); return true }
                }
                log("ubus 执行未确认成功，改走 LuCI WOL 页面…")
            } else log("ubus 登录无 session，改走 LuCI 页面…")
        } catch (e: Exception) { log("ubus 方式失败：${e.message}，改走 LuCI 页面…") }

        // 2) LuCI form login + WOL page
        val login = http(addr, "/cgi-bin/luci/", "POST",
            "luci_username=${enc(user)}&luci_password=${enc(pass)}", null, "application/x-www-form-urlencoded")
        val cookie = login.cookie
            ?: throw Exception("LuCI 登录失败，未拿到 session cookie（检查密码/Tailscale）")
        log("LuCI 登录成功。")
        val page = http(addr, "/cgi-bin/luci/admin/network/wol", "GET", null, cookie, null)
        if (page.code == 403 || page.body.contains("luci_password"))
            throw Exception("WOL 页面需重新登录或未装 luci-app-wol")
        val token = Regex("name=\"token\"[^>]*value=\"([^\"]+)\"").find(page.body)?.groupValues?.get(1) ?: ""
        val form = "token=${enc(token)}&cbi.submit=1&cbid.wol.1.mac=${enc(mac)}" +
            "&cbid.wol.1.iface=br-lan&mac=${enc(mac)}&iface=br-lan"
        val r = http(addr, "/cgi-bin/luci/admin/network/wol", "POST", form, cookie, "application/x-www-form-urlencoded")
        log("LuCI WOL 提交 → HTTP ${r.code}。请看 PC 是否开机（表单字段因固件版本可能不同）。")
        return r.code in 200..399
    }

    /** Probe PC online; null when no IP configured. */
    fun probe(c: WakeConfig, log: (String) -> Unit): Boolean? {
        val ip = c.ip.trim()
        if (ip.isEmpty()) { log("未填 PC IP，跳过在线探测（配置管理可填）。"); return null }
        for (i in 0 until 6) {
            try {
                if (InetAddress.getByName(ip).isReachable(2000)) { log("PC 在线 ✓ $ip"); return true }
                log("探测 PC $ip …未响应(${i + 1}/6)")
                Thread.sleep(5000)
            } catch (e: Exception) { log("探测失败：${e.message}"); return false }
        }
        log("PC 暂未响应，可能还在开机或 IP 不对。")
        return false
    }

    /** Quick OpenWrt reachability (TCP connect to :80). */
    fun openWrtReachable(c: WakeConfig): Boolean = try {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress(c.host.trim(), 80), 3000); true }
    } catch (e: Exception) { false }

    private class Resp(var code: Int = 0, var body: String = "", var cookie: String? = null)

    private fun http(addr: String, path: String, method: String, body: String?,
                     cookie: String?, ctype: String?): Resp {
        val conn = URL("http://$addr$path").openConnection() as HttpURLConnection
        conn.connectTimeout = 8000; conn.readTimeout = 8000
        conn.requestMethod = method; conn.instanceFollowRedirects = false
        if (cookie != null) conn.setRequestProperty("Cookie", cookie)
        if (body != null) {
            conn.doOutput = true
            if (ctype != null) conn.setRequestProperty("Content-Type", ctype)
            conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
        }
        val r = Resp(); r.code = conn.responseCode
        conn.headerFields["Set-Cookie"]?.let { sc ->
            r.cookie = sc.joinToString("; ") { it.split(";")[0] }
        }
        val input = if (r.code >= 400) conn.errorStream else conn.inputStream
        if (input != null) r.body = String(readAll(input), StandardCharsets.UTF_8)
        return r
    }

    private fun readAll(input: java.io.InputStream): ByteArray {
        val o = ByteArrayOutputStream(); val buf = ByteArray(4096)
        while (true) { val n = input.read(buf); if (n <= 0) break; o.write(buf, 0, n) }
        return o.toByteArray()
    }

    private fun parseMac(mac: String): ByteArray {
        val p = mac.trim().split(Regex("[:\\-]"))
        require(p.size == 6) { "MAC 格式不对" }
        return ByteArray(6) { p[it].toInt(16).toByte() }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")
    private fun trim(s: String): String = if (s.length > 160) s.substring(0, 160) + "…" else s

    // ---- Keystore AES-GCM password storage ----
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null)
        if (ks.containsAlias("wolkey"))
            return (ks.getEntry("wolkey", null) as KeyStore.SecretKeyEntry).secretKey
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder("wolkey",
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return g.generateKey()
    }

    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key())
            Base64.encodeToString(c.iv, 0) + ":" +
                Base64.encodeToString(c.doFinal(plain.toByteArray(StandardCharsets.UTF_8)), 0)
        } catch (e: Exception) { "" }
    }

    fun decrypt(enc: String): String {
        if (enc.isEmpty() || !enc.contains(":")) return ""
        return try {
            val p = enc.split(":", limit = 2)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(p[0], 0)))
            String(c.doFinal(Base64.decode(p[1], 0)), StandardCharsets.UTF_8)
        } catch (e: Exception) { "" }
    }
}
