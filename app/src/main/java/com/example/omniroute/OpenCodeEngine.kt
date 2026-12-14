package com.example.omniroute

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Engine OpenCode (mode eksklusif kedua selain OmniRoute).
 *
 * Hanya mengurus sisi engine: unduh binary `opencode` yang di-pin dari npm,
 * verifikasi SHA-512 terhadap nilai pin, lalu susun argv `opencode serve`
 * untuk dijalankan di PRoot Debian yang sama dengan OmniRoute.
 *
 * Pilihan varian glibc (`@opencode/cli-linux-arm64`): binary ini hanya
 * butuh simbol GLIBC_2.17 ke atas, jadi bisa jalan langsung di rootfs
 * Debian bookworm Arkaroute tanpa memasang runtime musl. UI chat SENGAJA
 * tidak ada di sini — mode ini engine-only (dipakai client/API lain
 * di perangkat yang sama lewat 127.0.0.1:4096).
 */
object OpenCodeEngine {
    const val VERSION = "2.0.31"
    const val PORT = 4096
    private const val PKG = "cli-linux-arm64"
    private const val DOWNLOAD_URL =
        "https://registry.npmjs.org/@opencode/$PKG/-/$PKG-$VERSION.tgz"

    // SHA-512 tarball v2.0.31 persis seperti pin di Arkacode (EngineConfig).
    private const val PINNED_SHA512_HEX =
        "2c601c3833b837d2fee74f297d5a253313daa46c3e3b7546fc9a3ed5595bb8b0be4431fb2085fa1e2d5bc39a1f" +
        "0f871fb02fb3209b99fcd17b7073cd4af1f49b"

    fun engineDir(context: Context): File = File(context.filesDir, "engine")

    fun binaryFile(context: Context): File = File(engineDir(context), "opencode")

    fun isInstalled(context: Context): Boolean {
        val bin = binaryFile(context)
        if (!bin.isFile || !bin.canExecute()) return false
        val v = File(engineDir(context), "opencode.version").let {
            if (it.isFile) runCatching { it.readText() }.getOrDefault("") else ""
        }
        return v.trim() == VERSION
    }

    /** Password basic-auth server; dibuat sekali lalu disimpan di prefs. */
    fun password(context: Context): String {
        val existing = AppPrefs.snapshot(context).opencodePassword
        if (existing.isNotBlank()) return existing
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val pw = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        AppPrefs.setOpencodePassword(context, pw)
        return pw
    }

    /**
     * Pastikan binary terpasang. Blokir (unduhan ±93 MB) — hanya boleh
     * dipanggil dari background thread.
     */
    @Synchronized
    fun ensureInstalled(context: Context, onProgress: (String) -> Unit = {}) {
        if (isInstalled(context)) return
        val dir = engineDir(context).apply { mkdirs() }
        val archive = File(dir, "opencode.download.tgz")
        onProgress("mengunduh opencode v$VERSION (±93 MB)…")
        download(archive, onProgress)
        val actual = sha512Hex(archive)
        check(actual.equals(PINNED_SHA512_HEX, ignoreCase = true)) {
            "checksum opencode tidak cocok — unduhan dibatalkan"
        }
        onProgress("checksum cocok, mengekstrak binary…")
        val tmp = File(dir, "opencode.new")
        extractBinary(archive, tmp)
        archive.delete()
        val target = binaryFile(context)
        if (target.exists()) target.delete()
        check(tmp.renameTo(target)) { "gagal memasang binary opencode" }
        target.setExecutable(true, true)
        File(dir, "opencode.version").writeText(VERSION)
        onProgress("opencode v$VERSION terpasang")
    }

    private fun download(target: File, onProgress: (String) -> Unit) {
        val conn = (URL(DOWNLOAD_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Arkaroute/OpenCodeEngine")
        }
        try {
            check(conn.responseCode in 200..299) { "unduh opencode gagal: HTTP ${conn.responseCode}" }
            val total = conn.contentLengthLong
            var done = 0L
            var lastPct = -1
            target.parentFile?.mkdirs()
            conn.inputStream.use { input ->
                FileOutputStream(target).use { out ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct >= lastPct + 10) {
                                lastPct = pct
                                onProgress("mengunduh opencode… $pct%")
                            }
                        }
                    }
                }
            }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun sha512Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-512")
        file.inputStream().use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun extractBinary(tarGzFile: File, target: File) {
        var found = false
        GzipCompressorInputStream(BufferedInputStream(tarGzFile.inputStream())).use { gz ->
            TarArchiveInputStream(gz).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    if (entry.isDirectory) continue
                    if (entry.name.substringAfterLast('/') == "opencode") {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { o -> tar.copyTo(o) }
                        target.setExecutable(true, true)
                        found = true
                        break
                    }
                }
            }
        }
        check(found) { "arsip tidak berisi binary opencode" }
        check(target.canExecute()) { "binary tidak bisa di-exec" }
    }

    /**
     * argv proot untuk `opencode serve`. Guest melihat:
     *   /             <- files/proot/rootfs (Debian, sama dengan OmniRoute)
     *   /opt/arkacode <- files/engine (binary opencode hasil unduhan)
     */
    fun serveCommand(context: Context): List<String> {
        check(File(ProotRuntime.rootfs(context), "usr/bin").isDirectory) {
            "rootfs PRoot belum terpasang — pasang dulu lewat Install Engine (mode OmniRoute)"
        }
        check(isInstalled(context)) { "binary opencode belum terpasang" }
        return listOf(
            ProotRuntime.prootBinary(context),
            "--kill-on-exit", "-0",
            "-r", ProotRuntime.rootfs(context).absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", engineDir(context).absolutePath + ":/opt/arkacode",
            "-w", "/root",
            "/usr/bin/env", "-i",
            "HOME=/root",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "TERM=xterm",
            "OPENCODE_SERVER_PASSWORD=" + password(context),
            "/opt/arkacode/opencode", "serve",
            "--port", PORT.toString(),
            "--hostname", "127.0.0.1",
        )
    }
}
