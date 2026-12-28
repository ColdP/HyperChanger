// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.updater

import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import com.os4.musiccover.AppSettings
import com.os4.musiccover.BuildConfig
import com.os4.musiccover.LauncherIcon
import com.os4.musiccover.R
import com.os4.musiccover.extensionUser
import com.os4.musiccover.suBlocking
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The legacy app stays installed until the verified replacement has its private settings. */
internal object PackageMigration {
    enum class Stage { READY, DOWNLOAD, INSTALL, COPY, OPEN, FAILED }
    data class State(val stage: Stage = Stage.READY, val error: String? = null) {
        val running get() = stage != Stage.READY && stage != Stage.FAILED
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    private var checkingRoot = false

    @Synchronized
    fun start(context: Context) {
        if (!BuildConfig.LEGACY || checkingRoot || mutable.value.running || UpdateInstaller.inFlight) return
        checkingRoot = true
        val app = context.applicationContext
        scope.launch {
            try {
                if (!suBlocking("test \"\$(id -u)\" = 0", 60)) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(app, R.string.migrate_needs_root, Toast.LENGTH_LONG).show()
                    }
                    return@launch
                }
                mutable.value = State(Stage.DOWNLOAD)
                val prefs = app.getSharedPreferences("package_migration", 0)
                val existing = try {
                    app.packageManager.getApplicationInfo(PackageMigrationPolicy.CURRENT, 0)
                } catch (_: PackageManager.NameNotFoundException) { null }
                check(existing == null || prefs.getBoolean("installed_by_migration", false)) {
                    app.getString(R.string.migrate_new_app_installed)
                }
                val asset = UpdateApi.migrationApk()
                val apk = UpdateInstaller.migrationDownload(app, asset)
                mutable.value = State(Stage.INSTALL)
                val outcome = UpdateInstaller.rootInstall(apk, extensionUser)
                check(outcome == InstallOutcome.Installed) {
                    (outcome as? InstallOutcome.Failed)?.message ?: "Could not install the new app with root"
                }
                check(prefs.edit().putBoolean("installed_by_migration", true).commit()) { "Could not save migration state" }
                val target = app.packageManager.getApplicationInfo(PackageMigrationPolicy.CURRENT, 0).dataDir
                val source = app.applicationInfo.dataDir
                check(source != target && target.endsWith("/" + PackageMigrationPolicy.CURRENT)) { "Unexpected app data directory" }
                mutable.value = State(Stage.COPY)
                val backup = "/data/local/tmp/hmce-migration-$extensionUser-${System.currentTimeMillis()}"
                check(suBlocking("am force-stop --user $extensionUser ${PackageMigrationPolicy.CURRENT}")) {
                    "Could not stop the new app before copying settings"
                }
                val copyLog = File(app.cacheDir, "migration-copy.log")
                val copy = copyScript(source, target, backup, LauncherIcon.isHidden(app))
                // App mount isolation hides the replacement's data directory even from inherited su.
                val copyCommand = "nsenter -t 1 -m -- /system/bin/sh -c ${PackageMigrationPolicy.quote(copy)}"
                check(suBlocking("$copyCommand >${PackageMigrationPolicy.quote(copyLog.path)} 2>&1", 45)) {
                    "Settings copy failed; the legacy app was kept"
                }
                mutable.value = State(Stage.OPEN)
                // Detached, with no inherited pipes: uninstalling the legacy app kills this process.
                val handoff = "sleep 2; am start --user $extensionUser -n " +
                    "${PackageMigrationPolicy.CURRENT}/com.os4.musiccover.SetupActivity && " +
                    "pm uninstall --user $extensionUser ${PackageMigrationPolicy.LEGACY} && " +
                    // The settings are in the new app now; a failed step keeps the copy for a retry.
                    "rm -rf ${PackageMigrationPolicy.quote(backup)}"
                val q = PackageMigrationPolicy::quote
                check(suBlocking("nohup sh -c ${q(handoff)} </dev/null >${q("$backup/handoff.log")} 2>&1 &")) {
                    "Could not open the new app; the legacy app was kept"
                }
                // A successful handoff removes this process. If it is still here, allow a retry.
                delay(15_000)
                error("The legacy app is still installed; migration can be retried")
            } catch (e: Exception) {
                mutable.value = State(Stage.FAILED, e.message ?: e.javaClass.simpleName)
            } finally {
                synchronized(this@PackageMigration) { checkingRoot = false }
            }
        }
    }

    internal fun copyScript(source: String, target: String, backup: String, hiddenIcon: Boolean = false): String {
        val q = PackageMigrationPolicy::quote
        return """
            set -e
            test "${'$'}(id -u)" = 0
            test -d ${q(source)} && test -d ${q(target)}
            mkdir -m 700 ${q(backup)}
            if [ -d ${q("$source/shared_prefs")} ]; then cp -a ${q("$source/shared_prefs")} ${q(backup + "/")}; fi
            mkdir -p ${q("$backup/files")}
            if [ -d ${q("$source/files")} ]; then
              for f in ${q("$source/files") }/*; do
                [ -e "${'$'}f" ] || continue
                case "${'$'}{f##*/}" in mc-japanese|ttmlhub|cache*|${PackageMigrationPolicy.MARKER}) continue;; esac
                cp -a "${'$'}f" ${q("$backup/files/")}
              done
            fi
            uid=${'$'}(stat -c %u ${q(target)})
            case "${'$'}uid" in ''|*[!0-9]*) exit 1;; esac
            mkdir -p ${q("$target/shared_prefs")} ${q("$target/files")}
            if [ -d ${q("$backup/shared_prefs")} ]; then cp -a ${q("$backup/shared_prefs/.")} ${q("$target/shared_prefs/")}; fi
            cp -a ${q("$backup/files/.")} ${q("$target/files/")}
            printf '%s\n' ${q(if (hiddenIcon) "hidden" else "visible")} > ${q("$target/files/${PackageMigrationPolicy.MARKER}")}
            chown -R "${'$'}uid:${'$'}uid" ${q("$target/shared_prefs")} ${q("$target/files")}
            restorecon -RF ${q(target)}
        """.trimIndent()
    }

    /** Read before any Activity loads settings; the first new-host launch always starts setup. */
    fun consumeMarker(context: Context) {
        if (BuildConfig.LEGACY) return
        val marker = File(context.filesDir, PackageMigrationPolicy.MARKER)
        if (!marker.isFile) return
        LauncherIcon.setHidden(context, marker.readText().trim() == "hidden")
        val saved = context.getSharedPreferences(AppSettings.PREFS_NAME, 0).edit()
            .putBoolean("setup_done", false).putBoolean(PackageMigrationPolicy.SETUP_PENDING, true).commit()
        if (saved) marker.delete()
    }
}
