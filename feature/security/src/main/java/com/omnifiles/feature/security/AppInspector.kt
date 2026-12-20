package com.omnifiles.feature.security

import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import java.io.File
import java.time.LocalDate

/** Reads the facts [RiskEngine] needs from installed apps and from APK files. */
class AppInspector(private val ctx: Context) {
    private val pm = ctx.packageManager
    private val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS

    class InstalledApp(val facts: AppFacts, val apkPath: String?)

    /** User-installed apps (including updated system apps). Package info is fetched one app at a time: a single big query can overflow Binder. */
    @Suppress("DEPRECATION")
    fun installed(): List<InstalledApp> {
        val all = if (Build.VERSION.SDK_INT >= 33) pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0)) else pm.getInstalledPackages(0)
        return all.mapNotNull { base ->
            val f = base.applicationInfo?.flags ?: return@mapNotNull null
            val pureSystem = f and ApplicationInfo.FLAG_SYSTEM != 0 && f and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0
            if (pureSystem) return@mapNotNull null
            runCatching {
                val pi = fullInfo(base.packageName)
                InstalledApp(facts(pi, fromApk = false, installer = installerOf(base.packageName)), pi.applicationInfo?.sourceDir)
            }.getOrNull()
        }
    }

    @Suppress("DEPRECATION")
    fun apkFile(path: String): AppFacts? {
        val pi = (if (Build.VERSION.SDK_INT >= 33) pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(flags.toLong()))
        else pm.getPackageArchiveInfo(path, flags)) ?: return null
        pi.applicationInfo?.apply { sourceDir = path; publicSourceDir = path } // lets the label and icon resolve from the file
        return facts(pi, fromApk = true, installer = null)
    }

    @Suppress("DEPRECATION")
    private fun fullInfo(pkg: String): PackageInfo =
        if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong())) else pm.getPackageInfo(pkg, flags)

    @Suppress("DEPRECATION")
    private fun installerOf(pkg: String): String? =
        if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(pkg).installingPackageName else pm.getInstallerPackageName(pkg)

    private fun facts(pi: PackageInfo, fromApk: Boolean, installer: String?): AppFacts {
        val ai = pi.applicationInfo!!
        fun svc(permission: String) = pi.services?.any { it.permission == permission } == true
        return AppFacts(
            packageName = pi.packageName,
            label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(pi.packageName),
            permissions = pi.requestedPermissions?.toSet().orEmpty(),
            installer = installer,
            targetSdk = ai.targetSdkVersion,
            debuggable = ai.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
            hasAccessibilityService = svc("android.permission.BIND_ACCESSIBILITY_SERVICE"),
            hasDeviceAdmin = pi.receivers?.any { it.permission == "android.permission.BIND_DEVICE_ADMIN" } == true,
            hasNotificationListener = svc("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"),
            fromApkFile = fromApk,
        )
    }
}

object DeviceAuditCollector {
    private val SU_PATHS = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/system/app/Superuser.apk", "/data/adb/magisk")

    fun collect(ctx: Context): AuditFacts {
        val pm = ctx.packageManager
        val cr = ctx.contentResolver
        val dpm = ctx.getSystemService(DevicePolicyManager::class.java)
        fun label(pkg: String) = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

        val a11y = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            .split(':').filter { it.isNotBlank() }.map { label(it.substringBefore('/')) }.distinct()
        val admins = dpm.activeAdmins.orEmpty().map { label(it.packageName) }.distinct()
        val listeners = NotificationManagerCompat.getEnabledListenerPackages(ctx).map(::label)
        val status = dpm.storageEncryptionStatus
        val root = buildList {
            SU_PATHS.filter { File(it).exists() }.forEach { add(it) }
            if (Build.TAGS?.contains("test-keys") == true) add("test-keys build")
        }
        return AuditFacts(
            screenLock = ctx.getSystemService(KeyguardManager::class.java).isDeviceSecure,
            patchLevel = runCatching { LocalDate.parse(Build.VERSION.SECURITY_PATCH) }.getOrNull(),
            sdkInt = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE,
            adbEnabled = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) == 1,
            developerOptions = Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1,
            encrypted = status == DevicePolicyManager.ENCRYPTION_STATUS_ACTIVE ||
                status == DevicePolicyManager.ENCRYPTION_STATUS_ACTIVE_PER_USER ||
                status == DevicePolicyManager.ENCRYPTION_STATUS_ACTIVE_DEFAULT_KEY,
            rootHints = root,
            accessibilityApps = a11y, adminApps = admins, listenerApps = listeners,
            today = LocalDate.now(),
        )
    }
}
