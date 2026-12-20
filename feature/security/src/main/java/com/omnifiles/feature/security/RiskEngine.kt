package com.omnifiles.feature.security

enum class Level { LOW, MEDIUM, HIGH }

data class AppFacts(
    val packageName: String,
    val label: String,
    val permissions: Set<String>,
    val installer: String?,
    val targetSdk: Int,
    val debuggable: Boolean,
    val hasAccessibilityService: Boolean,
    val hasDeviceAdmin: Boolean,
    val hasNotificationListener: Boolean,
    val fromApkFile: Boolean = false,
)

data class Finding(val points: Int, val text: String)
data class Assessment(val score: Int, val level: Level, val findings: List<Finding>)

/**
 * Transparent, explainable risk indicators for an app or APK. This is NOT a malware verdict: many legitimate apps
 * (password managers, screen readers, VPNs) use these powers. Every point in the score is listed with its reason,
 * so the user can judge. For a verdict on a specific file, use the hash reputation lookup.
 */
object RiskEngine {
    private val TRUSTED_STORES = setOf(
        "com.android.vending", "com.sec.android.app.samsungapps", "com.amazon.venezia", "com.huawei.appmarket",
        "com.xiaomi.mipicks", "com.heytap.market", "org.fdroid.fdroid",
    )
    private const val P = "android.permission."

    fun assess(f: AppFacts): Assessment {
        val out = ArrayList<Finding>()
        fun add(points: Int, text: String) { out += Finding(points, text) }
        fun has(vararg n: String) = n.any { P + it in f.permissions }

        val sideloaded = !f.fromApkFile && (f.installer == null || f.installer !in TRUSTED_STORES)
        val sms = has("READ_SMS", "RECEIVE_SMS", "SEND_SMS", "RECEIVE_MMS", "RECEIVE_WAP_PUSH")
        val overlay = has("SYSTEM_ALERT_WINDOW")
        val installPkgs = has("REQUEST_INSTALL_PACKAGES")
        val internet = has("INTERNET")

        if (sideloaded) add(10, "Installed from outside a known app store")
        if (sms) add(12, "Can read or send text messages")
        if (f.hasAccessibilityService) add(20, "Runs an accessibility service (can read the screen and tap for you)")
        if (f.hasDeviceAdmin) add(15, "Can become a device administrator (hard to uninstall)")
        if (overlay) add(10, "Can draw over other apps")
        if (installPkgs) add(8, "Can install other apps")
        if (f.hasNotificationListener) add(10, "Can read all your notifications")
        if (has("READ_CONTACTS", "READ_CALL_LOG")) add(6, "Can read contacts or call history")
        if (has("RECORD_AUDIO") && has("CAMERA")) add(6, "Can use microphone and camera")
        if (has("ACCESS_BACKGROUND_LOCATION")) add(6, "Can track location in the background")
        if (has("QUERY_ALL_PACKAGES")) add(3, "Can see every app you have installed")
        if (f.debuggable) add(8, "Built as a debug version (unusual for a release app)")
        if (f.targetSdk in 1..22) add(8, "Built for very old Android, so it skips modern permission prompts")

        // Combinations that match how banking trojans and stalkerware typically work.
        if (sms && f.hasAccessibilityService) add(20, "Text messages plus accessibility is a classic banking-trojan combination")
        if (overlay && f.hasAccessibilityService) add(15, "Screen overlay plus accessibility can hide what it does")
        if (f.hasDeviceAdmin && sideloaded) add(10, "Device administrator from outside a store")
        if (sms && internet && sideloaded) add(10, "Reads messages, has internet access and came from outside a store")

        val score = out.sumOf { it.points }.coerceAtMost(100)
        val level = when { score >= 50 -> Level.HIGH; score >= 25 -> Level.MEDIUM; else -> Level.LOW }
        return Assessment(score, level, out.sortedByDescending { it.points })
    }
}
