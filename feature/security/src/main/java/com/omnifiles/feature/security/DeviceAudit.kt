package com.omnifiles.feature.security

import java.time.LocalDate
import java.time.temporal.ChronoUnit

enum class Status { OK, WARN, BAD }

data class AuditCheck(
    val id: String,
    val title: String,
    val status: Status,
    val detail: String,
    /** A Settings screen where the user can fix it, if there is one. */
    val settingsAction: String? = null,
)

data class AuditFacts(
    val screenLock: Boolean,
    val patchLevel: LocalDate?,
    val sdkInt: Int,
    val androidRelease: String,
    val adbEnabled: Boolean,
    val developerOptions: Boolean,
    val encrypted: Boolean,
    val rootHints: List<String>,
    val accessibilityApps: List<String>,
    val adminApps: List<String>,
    val listenerApps: List<String>,
    val today: LocalDate,
)

object DeviceAudit {
    private const val SECURITY = "android.settings.SECURITY_SETTINGS"
    private const val DEVELOPER = "android.settings.APPLICATION_DEVELOPMENT_SETTINGS"
    private const val ACCESSIBILITY = "android.settings.ACCESSIBILITY_SETTINGS"

    fun evaluate(f: AuditFacts): List<AuditCheck> {
        val checks = ArrayList<AuditCheck>()
        fun add(id: String, title: String, s: Status, detail: String, action: String? = null) { checks += AuditCheck(id, title, s, detail, action) }

        if (f.screenLock) add("lock", "Screen lock", Status.OK, "A PIN, pattern, password or biometric is set.")
        else add("lock", "Screen lock", Status.BAD, "Anyone who picks up the phone can open it. Set a PIN or password.", SECURITY)

        val days = f.patchLevel?.let { ChronoUnit.DAYS.between(it, f.today) }
        when {
            days == null -> add("patch", "Security patch", Status.WARN, "Couldn't read the patch date.", "android.settings.SYSTEM_UPDATE_SETTINGS")
            days <= 120 -> add("patch", "Security patch", Status.OK, "Patch level ${f.patchLevel} ($days days old).")
            days <= 270 -> add("patch", "Security patch", Status.WARN, "Patch level ${f.patchLevel} is $days days old. Check for a system update.", "android.settings.SYSTEM_UPDATE_SETTINGS")
            else -> add("patch", "Security patch", Status.BAD, "Patch level ${f.patchLevel} is $days days old: known vulnerabilities may be unfixed.", "android.settings.SYSTEM_UPDATE_SETTINGS")
        }

        when {
            f.sdkInt <= 31 -> add("android", "Android version", Status.BAD, "Android ${f.androidRelease} no longer receives security updates from Google. Check your manufacturer's policy.")
            f.sdkInt <= 33 -> add("android", "Android version", Status.WARN, "Android ${f.androidRelease} is getting old. Check how long your manufacturer keeps updating it.")
            else -> add("android", "Android version", Status.OK, "Android ${f.androidRelease}.")
        }

        if (f.encrypted) add("encryption", "Storage encryption", Status.OK, "Your data is encrypted on the device.")
        else add("encryption", "Storage encryption", Status.BAD, "Storage is not encrypted.", SECURITY)

        if (f.adbEnabled) add("adb", "USB debugging", Status.WARN, "Leaving it on lets a connected computer control the phone. Turn it off unless you need it.", DEVELOPER)
        else add("adb", "USB debugging", Status.OK, "Off.")

        if (f.developerOptions) add("dev", "Developer options", Status.WARN, "Enabled. Fine for developers, unnecessary for most people.", DEVELOPER)
        else add("dev", "Developer options", Status.OK, "Off.")

        if (f.rootHints.isEmpty()) add("root", "Root access", Status.OK, "No signs of root.")
        else add("root", "Root access", Status.WARN, "Signs of root: ${f.rootHints.joinToString()}. Root weakens Android's protections.")

        fun listCheck(id: String, title: String, apps: List<String>, none: String, warn: String, action: String?) {
            if (apps.isEmpty()) add(id, title, Status.OK, none) else add(id, title, Status.WARN, "$warn ${apps.joinToString()}", action)
        }
        listCheck("a11y", "Accessibility services", f.accessibilityApps, "No app uses accessibility services.",
            "These apps can read your screen and act for you. Keep only ones you trust:", ACCESSIBILITY)
        listCheck("admin", "Device administrators", f.adminApps, "No device administrator apps.",
            "These apps have extra control and resist uninstalling:", SECURITY)
        listCheck("notif", "Notification access", f.listenerApps, "No app reads your notifications.",
            "These apps can read all your notifications:", "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
        return checks
    }

    /** 0 to 100: OK earns full credit, WARN earns 25%, and BAD earns none. */
    fun score(checks: List<AuditCheck>): Int {
        if (checks.isEmpty()) return 0
        val points = checks.sumOf {
            when (it.status) {
                Status.OK -> 4
                Status.WARN -> 1
                Status.BAD -> 0
            }.toInt()
        }
        return points * 100 / (checks.size * 4)
    }
}
