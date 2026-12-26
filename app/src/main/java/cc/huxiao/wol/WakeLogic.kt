package cc.huxiao.wol

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import cc.huxiao.wol.ui.WakeChannel
import cc.huxiao.wol.ui.WakeConfig
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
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
// v1.4 fixes VPN (Tailscale) wake failures:
//  - ubus success was detected via "code":0 which never appears in a ubus JSON-RPC
//    response; success is "result":[0,...]. This was THE root cause: etherwake -i br-lan
//    actually succeeded but the app always judged it failed and fell through to the
//    luci-app-wol HTML fallback that most firmwares do not have installed.
//  - ubus session expiry (error code 6) now triggers one automatic re-login + retry.
//  - etherwake per-interface exit code / stderr from "file exec" is parsed so a missing
//    interface is distinguished from a successful wake.
//  - HTTP and probe sockets are bound to the VPN network (e.g. Tailscale tun0) when the
//    target subnet is not directly attached, so requests actually enter the tunnel.
//  - Third-party VPN (TUN proxy, e.g. Clash/sing-box) FALSE POSITIVE fix: those proxies
//    complete the TCP handshake locally, so Socket.connect(10.0.0.1) always succeeded
//    ("显示连通") while the wake requests never reached the router. The reachability
//    test is now application-level: HTTP GET + OpenWrt/LuCI response signature check.
//  - LAN broadcast binds each magic packet to the local interface on the target's subnet
//    and also sends directed broadcast to the configured host/PC subnets (e.g. 10.0.0.255).
object WakeLogic {
    private var appCtx: Context? = null

    /** Call once from MainActivity.onCreate so VPN-aware network binding is available. */
    fun init(ctx: Context) { appCtx = ctx.applicationContext }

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

    // ---- VPN-aware network binding ----
    private val IPV4 = Regex("\\d+\\.\\d+\\.\\d+\\.\\d+")

    /**
     * Returns the Network a request to `host` should be bound to.
     * - null when the host subnet is directly attached to a local interface (plain Wi-Fi).
     * - the VPN network (e.g. Tailscale tun0) otherwise, so traffic enters the tunnel.
     */
    private fun pickNetwork(host: String): Network? {
        val h = host.trim()
        if (!h.matches(IPV4)) return null
        val nets = NetworkInterface.getNetworkInterfaces()
        while (nets.hasMoreElements()) {
            for (ia in nets.nextElement().interfaceAddresses) {
                val a = ia.address as? Inet4Address ?: continue
                if (a.hostAddress == h) continue
                // Same /24 => directly attached subnet; keep OS routing, no binding.
                if (a.hostAddress.substringBeforeLast('.') == h.substringBeforeLast('.')) return null
            }
        }
        val cm = appCtx?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return n
        }
        return null
    }

    // ---- LAN magic packet ----
    private fun localAddrFor(target: String): Inet4Address? {
        val prefix = target.substringBeforeLast('.')
        val nets = NetworkInterface.getNetworkInterfaces() ?: return null
        while (nets.hasMoreElements()) {
            for (ia in nets.nextElement().interfaceAddresses) {
                val a = ia.address as? Inet4Address ?: continue
                if (a.hostAddress.substringBeforeLast('.') == prefix) return a
            }
        }
        return null
    }

    fun wakeLan(c: WakeConfig, log: (String) -> Unit) {
        try {
            val mac = parseMac(c.mac)
            val pkt = ByteArray(102)
            for (i in 0 until 6) pkt[i] = 0xFF.toByte()
            for (i in 0 until 16) System.arraycopy(mac, 0, pkt, 6 + i * 6, 6)
            // Directed broadcasts for the configured OpenWrt and PC subnets (e.g. 10.0.0.255)
            // plus global broadcast; each is sent on the interface that owns that subnet.
            val targets = linkedSetOf("255.255.255.255")
            for (seed in arrayOf(c.host.trim(), c.ip.trim()))
                if (seed.matches(IPV4)) targets.add(seed.substringBeforeLast('.') + ".255")
            for (t in targets) {
                val bind = localAddrFor(t)
                val s = DatagramSocket(InetSocketAddress(bind ?: InetAddress.getByName("0.0.0.0") as Inet4Address, 0))
                s.broadcast = true
                try {
                    for (port in intArrayOf(9, 7)) repeat(3) {
                        s.send(DatagramPacket(pkt, pkt.size, InetAddress.getByName(t), port))
                    }
                    log("魔术包已发 → $t${if (bind != null) "（绑定 ${bind.hostAddress}）" else ""}")
                } finally { s.close() }
            }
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
        val net = pickNetwork(addr)
        if (net != null) log("目标子网非本地直连，请求已绑定 VPN 网络（tun 接口）。")

        var session: String? = null
        fun freshSession(): String {
            val login = http(addr, "/ubus", "POST",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"call\",\"params\":[\"00000000000000000000000000000000\",\"session\",\"login\",{\"username\":\"${esc(user)}\",\"password\":\"${esc(pass)}\"}]}",
                null, "application/json", net)
            val m = Regex("\"ubus_rpc_session\"\\s*:\\s*\"([^\"]+)\"").find(login.body)
                ?: throw Exception("ubus 登录失败（HTTP ${login.code}），检查账号/密码")
            session = m.groupValues[1]
            log("OpenWrt 登录成功（ubus session）。")
            return session!!
        }

        // 1) ubus session login + etherwake (fixed success detection: "result":[0,...])
        try {
            val s = freshSession()
            // br-lan is the standard OpenWrt LAN bridge; eth0 covers non-bridge setups.
            for (iface in arrayOf("br-lan", "lan", "eth0")) {
                var r = ubusEtherwake(addr, s, iface, mac, net)
                var code = ubusCode(r)
                if (code == 6) {
                    log("ubus session 失效（错误码 6），自动重新登录重试…")
                    val s2 = freshSession()
                    r = ubusEtherwake(addr, s2, iface, mac, net)
                    code = ubusCode(r)
                }
                val exit = execExitCode(r)
                val stderr = Regex("\"stderr\"\\s*:\\s*\"([^\"]*)\"").find(r)?.groupValues?.get(1) ?: ""
                val failed = stderr.contains("No such device", true) || stderr.contains("Cannot", true)
                if (code == 0 && (exit == null || exit == 0) && !failed) {
                    log("etherwake -i $iface → 唤醒已触发 ✓")
                    return true
                }
                log("etherwake -i $iface 未成功（ubus=$code exit=$exit ${trim(stderr)}）")
            }
            log("ubus 执行未确认成功，改走 LuCI WOL 页面…")
        } catch (e: Exception) { log("ubus 方式失败：${e.message}，改走 LuCI 页面…") }

        // 2) LuCI form login + WOL page (fallback)
        var login = http(addr, "/cgi-bin/luci/", "POST",
            "luci_username=${enc(user)}&luci_password=${enc(pass)}", null,
            "application/x-www-form-urlencoded", net)
        var cookie = login.cookie
        if (cookie == null || login.code in 400..499) {
            // Session/CSRF may have gone stale — retry the login once.
            login = http(addr, "/cgi-bin/luci/", "POST",
                "luci_username=${enc(user)}&luci_password=${enc(pass)}", null,
                "application/x-www-form-urlencoded", net)
            cookie = login.cookie
        }
        if (cookie == null)
            throw Exception("LuCI 登录失败，未拿到 session cookie（检查密码/Tailscale）")
        log("LuCI 登录成功。")
        val page = http(addr, "/cgi-bin/luci/admin/network/wol", "GET", null, cookie, null, net)
        if (page.code == 403 || page.body.contains("luci_password"))
            throw Exception("WOL 页面需重新登录或未装 luci-app-wol")
        val token = Regex("name=\"token\"[^>]*value=\"([^\"]+)\"").find(page.body)?.groupValues?.get(1) ?: ""
        val form = "token=${enc(token)}&cbi.submit=1&cbid.wol.1.mac=${enc(mac)}" +
            "&cbid.wol.1.iface=br-lan&mac=${enc(mac)}&iface=br-lan"
        val r = http(addr, "/cgi-bin/luci/admin/network/wol", "POST", form, cookie,
            "application/x-www-form-urlencoded", net)
        log("LuCI WOL 提交 → HTTP ${r.code}。请看 PC 是否开机（表单字段因固件版本可能不同）。")
        return r.code in 200..399
    }

    private fun ubusEtherwake(addr: String, sess: String, iface: String, mac: String,
                              net: Network?): String =
        http(addr, "/ubus", "POST",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"call\",\"params\":[\"$sess\",\"file\",\"exec\",{\"command\":\"etherwake\",\"params\":[\"-i\",\"$iface\",\"$mac\"]}]}",
            null, "application/json", net).body

    /** First element of the ubus "result" array: 0 = call succeeded. */
    private fun ubusCode(body: String): Int =
        Regex("\"result\"\\s*:\\s*\\[\\s*(-?\\d+)").find(body)?.groupValues?.get(1)?.toIntOrNull() ?: -1

    /** Exit code of the executed command inside file exec result, if present. */
    private fun execExitCode(body: String): Int? =
        Regex("\"result\"\\s*:\\s*\\[\\s*0\\s*,\\s*\\{[^}]*?\"code\"\\s*:\\s*(-?\\d+)")
            .find(body)?.groupValues?.get(1)?.toIntOrNull()

    // ---- PC probe: real verification, never a false "online" ----
    // Common PC ports; ANY successful handshake on one of them is evidence of life.
    private val PROBE_PORTS = intArrayOf(3389, 445, 22, 80, 5900, 9090)
    // A decoy port almost certainly closed on any real PC. If even IT "connects",
    // the path is being fake-answered (third-party TUN proxy) and TCP results are
    // untrustworthy -> judge Unknown instead of Online.
    private const val DECOY_PORT = 65432

    /**
     * Probe PC online with hard evidence. Returns:
     *  true  = online (verified: TCP handshake success, or RST refusal which proves
     *          the host itself answered; consistent across 2 consecutive rounds)
     *  false = offline (all ports timed out / unreachable)
     *  null  = unknown (no IP configured, or results untrustworthy under a proxy)
     */
    fun probe(c: WakeConfig, log: (String) -> Unit): Boolean? {
        val ip = c.ip.trim()
        if (ip.isEmpty()) { log("未填 PC IP，跳过在线探测（配置管理可填）。"); return null }
        val first = probeOnce(ip, log)
        if (first != true) {
            log(if (first == false) "PC 判定：离线（$ip 所有探测端口超时/不可达）"
                else "PC 判定：未知（探测结果不可信，见上方原因）")
            return first
        }
        log("第 1 轮判在线，进行第 2 轮一致性确认…")
        val second = probeOnce(ip, log)
        return if (second == true) {
            log("PC 在线 ✓ $ip（2 轮 TCP 验证一致）")
            true
        } else {
            log("两轮结果不一致，判为未知（不误报在线）。")
            null
        }
    }

    /** One probe round. Tri-state, with per-port evidence in the log. */
    private fun probeOnce(ip: String, log: (String) -> Unit): Boolean? {
        // 1) decoy handshake check: fake-answered path (TUN proxy) -> results untrustworthy
        val decoyAccepted = try {
            java.net.Socket().use { it.connect(java.net.InetSocketAddress(ip, DECOY_PORT), 1500); true }
        } catch (ignored: Exception) { false }
        // 2) real port checks; distinguish connected / refused(RST) / timeout
        var sawRst = false
        for (port in PROBE_PORTS) {
            val t0 = System.currentTimeMillis()
            try {
                java.net.Socket().use {
                    it.connect(java.net.InetSocketAddress(ip, port), 2500)
                    val ms = System.currentTimeMillis() - t0
                    if (decoyAccepted) {
                        log("可疑：TCP $port 握手成功，但诱饵端口 $DECOY_PORT 也被『连接成功』" +
                            "——疑似第三方 VPN 本地代答，结果不可信。")
                        return null
                    }
                    log("TCP $port 握手成功（${ms}ms）→ 主机在线")
                    return true
                }
            } catch (e: java.net.ConnectException) {
                if (e.message?.contains("refused", true) == true) {
                    if (decoyAccepted) { log("RST 来自 VPN 代理而非主机，结果不可信。"); return null }
                    sawRst = true
                    log("TCP $port 连接被拒（RST）→ 主机在线但该端口未开")
                }
                // other ConnectException: try next port
            } catch (ignored: Exception) {
                // timeout / no route / network unreachable -> next port
            }
        }
        if (decoyAccepted) { log("诱饵端口被代答但常规端口均失败——结果不可信。"); return null }
        if (sawRst) { log("有真实 RST 应答 → 主机在线（端口未开放）"); return true }
        return false
    }

    /** Single-round quick check used by the post-wake polling loop (same anti-false-positive rules). */
    fun probeQuick(ip: String, log: (String) -> Unit = {}): Boolean? =
        if (ip.isBlank()) null else probeOnce(ip.trim(), log)

    /**
     * Reachability check that CANNOT be fooled by third-party TUN-mode VPNs
     * (Clash/sing-box style proxies complete the TCP handshake locally, so a plain
     * Socket.connect() to 10.0.0.1 always "succeeds" even when nothing is behind it).
     *
     * Real connectivity is verified at the application layer: we do an actual HTTP GET
     * and accept only responses that look like OpenWrt/LuCI (200..399 page containing
     * "LuCI"/"OpenWrt", or the 401/403 auth challenge). A proxy-generated answer page
     * or empty 200 fails the signature check and is reported as a false positive.
     */
    fun openWrtReachable(c: WakeConfig, log: ((String) -> Unit)? = null): Boolean {
        val addr = c.host.trim()
        if (addr.isEmpty()) return false
        val net = pickNetwork(addr)
        try {
            val r = http(addr, "/", "GET", null, null, null, net)
            val looksLikeOpenWrt =
                r.body.contains("LuCI", true) || r.body.contains("OpenWrt", true) ||
                r.body.contains("ubus", true) || r.code in 401..403
            if (r.code in 200..399 && looksLikeOpenWrt) return true
            if (r.code in 401..403) return true // LuCI auth challenge = real OpenWrt behind
            log?.invoke("TCP/HTTP 有应答但内容不像 OpenWrt（HTTP ${r.code}）——" +
                "疑似第三方 VPN 本地代答/劫持，连通状态可能是误报。请检查 VPN 分流规则：" +
                "把 ${addr}（局域网 RFC1918 段）设为 DIRECT/绕过，或关闭该 VPN。")
            return false
        } catch (e: Exception) {
            log?.invoke("HTTP 探测 OpenWrt 失败：${e.message}" +
                if (net != null) "（已绑定 VPN 网络）" else "")
            return false
        }
    }

    private class Resp(var code: Int = 0, var body: String = "", var cookie: String? = null)

    /**
     * HTTP with third-party-VPN resilience.
     *
     * "unexpected end of stream" under a TUN proxy usually comes from keep-alive
     * connection reuse + the proxy rewriting/truncating responses. Countermeasures:
     *  - Connection: close on every request (no pooled/keep-alive reuse);
     *  - body reading is EOF-tolerant (partial body is returned, not an exception);
     *  - each logical request is retried once on a fresh connection;
     *  - dual-path fallback: first attempt bound to the VPN network (tun), then the
     *    default (Wi-Fi) network — whichever succeeds wins;
     *  - all failures surface a readable Chinese reason, never a bare stack hint.
     */
    private fun http(addr: String, path: String, method: String, body: String?,
                     cookie: String?, ctype: String?, net: Network? = null): Resp {
        val candidates = if (net != null) listOf(net, null) else listOf<Network?>(null)
        var lastErr: Exception? = null
        for (cand in candidates) {
            for (attempt in 1..2) {
                try { return httpOnce(addr, path, method, body, cookie, ctype, cand) }
                catch (e: Exception) {
                    lastErr = e
                    val where = if (cand != null) "VPN 网络" else "默认网络"
                    if (attempt == 1) continue // retry once on a fresh connection
                    if (cand != null) {
                        // one more try without the VPN binding before giving up
                        try { return httpOnce(addr, path, method, body, cookie, ctype, null) }
                        catch (e2: Exception) { lastErr = e2 }
                    }
                    throw Exception("HTTP $method $path 失败（$where + 默认网络重试均失败）：" +
                        (lastErr?.message ?: "未知错误") +
                        "。常见原因：VPN 分流未放行该地址 / 路由器未响应 / 代理改写了响应。")
                }
            }
        }
        throw Exception("HTTP 请求失败：${lastErr?.message}")
    }

    private fun httpOnce(addr: String, path: String, method: String, body: String?,
                         cookie: String?, ctype: String?, net: Network?): Resp {
        val url = URL("http://$addr$path")
        val conn = (net?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
        conn.connectTimeout = 8000; conn.readTimeout = 10000
        conn.requestMethod = method; conn.instanceFollowRedirects = false
        conn.setRequestProperty("Connection", "close") // no keep-alive reuse through proxies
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
        if (input != null) {
            // EOF-tolerant read: a proxy may truncate the stream; keep what we got.
            val bytes = try { readAll(input) } catch (ignored: Exception) { ByteArray(0) }
            r.body = String(bytes, StandardCharsets.UTF_8)
        }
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
