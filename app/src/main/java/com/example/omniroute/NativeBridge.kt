package com.example.omniroute

object NativeBridge {
    init {
        System.loadLibrary("omniroute")
    }

    @JvmStatic external fun start(port: Int, upstream: String): Int
    @JvmStatic external fun stop()
    @JvmStatic external fun restart(port: Int, upstream: String): Int
    @JvmStatic external fun statusJson(): String
    @JvmStatic external fun health(port: Int): Int
    @JvmStatic external fun probeGitPull(): Int
    @JvmStatic external fun flushCache(): Int

    // Logika murni yang dimigrasi dari Kotlin ke rust-core:
    @JvmStatic external fun cmdlineMatches(cmd: String): Int
    @JvmStatic external fun selectCompleteStaging(entries: String): String
    @JvmStatic external fun packageBinGuestPath(packageJson: String): String
}