package cc.huxiao.wol

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app update checker for GitHub Releases (zsl670324/huxiao-wol).
 *
 * Check order (anti rate-limit):
 *  1. releases.atom  — no rate limit, parsed for the newest tag + changelog;
 *     the APK asset URL is resolved from the releases "expanded_assets" HTML page,
 *     also no API quota.
 *  2. GitHub API /releases/latest — ONLY a fallback when atom/asset page parsing
 *     fails; a 403 is surfaced as a rate-limit hint instead of a generic error.
 *
 * Download: the resolved GitHub asset URL is tried against a list of mirror
 * prefixes (official first, then acceleration mirrors); each failure auto-falls
 * back to the next source.
 */
object UpdateManager {
    const val REPO = "zsl670324/huxiao-wol"
    private const val BASE = "https://github.com/$REPO"
    private const val ATOM_URL = "$BASE/releases.atom"
    private const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"

    /** Download source prefixes, tried in order; first is the official GitHub URL. */
    val MIRRORS = listOf(
        "https://github.com" to "官方直连",
        "https://ghfast.top/https://github.com" to "镜像 ghfast.top",
        "https://gh-proxy.com/https://github.com" to "镜像 gh-proxy.com",
        "https://mirror.ghproxy.com/https://github.com" to "镜像 mirror.ghproxy.com"
    )

    data class Info(
        val version: String,       // e.g. "1.5" (tag prefix stripped)
        val changelog: String,
        val apkUrl: String,        // full https://github.com/.../releases/download/... URL
        val via: String            // which path produced it: "releases.atom" / "GitHub API"
    )

    // ---- version helpers ----
    fun normalize(v: String): String = v.trim().removePrefix("v").removePrefix("V").trim()

    fun isNewer(latest: String, current: String): Boolean {
        val a = normalize(latest).split(".").map { it.toIntOrNull() ?: 0 }
        val b = normalize(current).split(".").map { it.toIntOrNull() ?: 0 }
        val n = maxOf(a.size, b.size)
        for (i in 0 until n) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun currentVersion(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""

    // ---- check ----
    fun check(log: (String) -> Unit = {}): Info {
        try {
            val atom = http(ATOM_URL, "GET", null, 10000)
            if (atom.code == 200) {
                val entry = Regex("<entry>([\\s\\S]*?)</entry>").find(atom.body)?.groupValues?.get(1)
                if (entry != null) {
                    // GitHub atom ids look like "tag:github.com,2008:Repository/1512005123/v1.3"
                    // (NOT a /tag/ URL); the alternate link carries the canonical tag URL.
                    val tag = Regex("<link[^>]*?rel=\"alternate\"[^>]*?href=\"[^\"]*?/releases/tag/([^\"<\\s]+)\"")
                        .find(entry)?.groupValues?.get(1)
                        ?: Regex("<id>[^<]*?/([^<\\s/]+)</id>").find(entry)?.groupValues?.get(1)
                    val title = Regex("<title>([\\s\\S]*?)</title>").find(entry)?.groupValues?.get(1) ?: tag
                    val changelog = Regex("<content[^>]*>([\\s\\S]*?)</content>").find(entry)
                        ?.groupValues?.get(1)?.trim()?.unescape() ?: ""
                    if (!tag.isNullOrBlank()) {
                        val apk = resolveAssetByPage(tag, log)
                        if (apk != null) {
                            log("检查更新成功（releases.atom，最新 $tag）")
                            return Info(normalize(tag), changelog.ifEmpty { title ?: tag }, apk, "releases.atom")
                        }
                        log("已从 atom 拿到版本 $tag，但资产页未解析到 .apk，改用 GitHub API…")
                    }
                }
            } else log("releases.atom 返回 HTTP ${atom.code}，改用 GitHub API…")
        } catch (e: Exception) { log("releases.atom 解析失败：${e.message}，改用 GitHub API…") }

        // Fallback: GitHub API (rate-limited; 403 -> clear hint)
        try {
            val r = http(API_URL, "GET", """{"Accept":"application/vnd.github+json"}""", 10000)
            if (r.code == 403) throw Exception("GitHub API 403 限流（requests 配额用尽），请稍后再试")
            if (r.code != 200) throw Exception("GitHub API 返回 HTTP ${r.code}")
            val tag = Regex("\"tag_name\"\\s*:\\s*\"([^\"]+)\"").find(r.body)?.groupValues?.get(1)
                ?: throw Exception("响应中无 tag_name")
            val apk = Regex("\"browser_download_url\"\\s*:\\s*\"([^\"]*\\.apk)\"").find(r.body)
                ?.groupValues?.get(1) ?: throw Exception("该 Release 没有 .apk 资产")
            val changelog = Regex("\"body\"\\s*:\\s*\"([\\s\\S]*?)\"\\s*,\\s*\"draft\"")
                .find(r.body)?.groupValues?.get(1)?.replace("\\n", "\n") ?: ""
            log("检查更新成功（GitHub API，最新 $tag）")
            return Info(normalize(tag), changelog.ifEmpty { tag }, apk, "GitHub API")
        } catch (e: Exception) { throw Exception("检查更新失败：${e.message}") }
    }

    /** Resolve the APK download URL from the releases expanded_assets page (no API quota). */
    private fun resolveAssetByPage(tag: String, log: (String) -> Unit): String? = try {
        val page = http("$BASE/releases/expanded_assets/$tag", "GET", null, 10000)
        if (page.code == 200) {
            val rel = Regex("href=\"([^\"]*?/releases/download/[^\"']*?\\.apk)\"")
                .find(page.body)?.groupValues?.get(1) ?: return null
            if (rel.startsWith("http")) rel else "https://github.com" + rel
        } else { log("expanded_assets 返回 HTTP ${page.code}"); null }
    } catch (e: Exception) { log("expanded_assets 请求失败：${e.message}"); null }

    // ---- download with mirror fallback ----
    fun download(ctx: Context, info: Info, onProgress: (Int) -> Unit, log: (String) -> Unit): File {
        val dir = File(ctx.cacheDir, "apk").apply { mkdirs() }
        val dest = File(dir, "huxiao-wol-${info.version}.apk")
        var lastErr: Exception? = null
        for ((prefix, name) in MIRRORS) {
            try {
                log("开始下载（$name）…")
                val url = if (info.apkUrl.startsWith("https://github.com"))
                    prefix + info.apkUrl.removePrefix("https://github.com") else info.apkUrl
                val f = downloadTo(url, dest, onProgress)
                log("下载完成（$name）：${f.length() / 1024 / 1024}MB")
                return f
            } catch (e: Exception) {
                lastErr = e; log("$name 下载失败：${e.message}，自动切换下一个源…")
                dest.delete()
            }
        }
        throw Exception("全部下载源均失败：${lastErr?.message}")
    }

    private fun downloadTo(url: String, dest: File, onProgress: (Int) -> Unit): File {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000; conn.readTimeout = 20000
        conn.instanceFollowRedirects = true
        if (conn.responseCode >= 400) throw Exception("HTTP ${conn.responseCode}")
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            File(dest.path + ".part").outputStream().use { out ->
                val buf = ByteArray(16384); var n: Int; var read = 0L; var lastPct = -1
                while (true) {
                    n = input.read(buf); if (n <= 0) break
                    out.write(buf, 0, n); read += n
                    if (total > 0) {
                        val pct = (read * 100 / total).toInt()
                        if (pct != lastPct && pct % 5 == 0) { onProgress(pct); lastPct = pct }
                    }
                }
            }
        }
        val part = File(dest.path + ".part")
        if (part.length() < 1_000_000) throw Exception("下载内容过小（${part.length()}B），疑似镜像返回错误页")
        part.renameTo(dest)
        return dest
    }

    // ---- install (unknown-sources flow) ----
    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apk)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }

    private fun String.unescape(): String = this
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&amp;", "&")

    private fun http(url: String, method: String, headerBody: String?, timeout: Int): Resp {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = timeout; conn.readTimeout = timeout
        conn.requestMethod = method; conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", "huxiao-wol-updater")
        if (url == API_URL && headerBody != null)
            conn.setRequestProperty("Accept", "application/vnd.github+json")
        val r = Resp()
        r.code = conn.responseCode
        val input = if (r.code >= 400) conn.errorStream else conn.inputStream
        if (input != null) r.body = input.readBytes().toString(Charsets.UTF_8)
        return r
    }

    private class Resp(var code: Int = 0, var body: String = "")
}
