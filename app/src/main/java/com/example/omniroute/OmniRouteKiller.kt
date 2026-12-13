package com.example.omniroute

import android.system.Os
import java.io.File

/**
 * Membunuh proses OmniRoute/PRoot yang masih hidup di perangkat.
 * Dipakai tombol "Kill" supaya port yang sudah terikat bisa dibebaskan
 * (error "Port ... is already in use by an unknown process").
 */
object OmniRouteKiller {

    /** Daftar PID proses omniroute/proot milik uid app ini. */
    fun findPids(): List<Int> {
        val pids = mutableListOf<Int>()
        val entries = File("/proc").listFiles() ?: return pids
        for (dir in entries) {
            val pid = dir.name.toIntOrNull() ?: continue
            if (pid <= 1) continue
            val cmd = try {
                File(dir, "cmdline").readBytes().toString(Charsets.ISO_8859_1).replace('\u0000', ' ')
            } catch (_: Exception) {
                continue // proses milik app lain: tidak boleh dibaca/dibunuh
            }
            if (matches(cmd)) pids += pid
        }
        return pids
    }

    /** Bunuh semua proses yang cocok. Return jumlah proses yang mati. */
    fun killAll(): Int {
        var killed = 0
        findPids().forEach { pid ->
            try {
                Os.kill(pid, 9) // SIGKILL
                killed++
            } catch (_: Exception) {
                // sudah mati / tidak diizinkan
            }
        }
        return killed
    }

    // Keputusan pencocokan ada di Rust (rust-core `cmdline_matches_omniroute`);
    // di sini tersisa hanya pemindaian /proc dan Os.kill.
    private fun matches(cmd: String): Boolean = NativeBridge.cmdlineMatches(cmd) == 1
}
