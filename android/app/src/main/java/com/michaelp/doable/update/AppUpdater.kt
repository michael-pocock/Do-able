package com.michaelp.doable.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

/**
 * Checks GitHub for a newer signed APK, downloads it and hands it to Android's installer.
 * Android only accepts it over this app when it is signed with the same key, so a wrong file
 * can't replace the app.
 */
class AppUpdater(private val context: Context, private val http: OkHttpClient) {
    sealed interface State {
        data object Idle : State
        data class Available(val release: AppRelease) : State
        data class Downloading(val release: AppRelease, val percent: Int) : State
        data class Installing(val release: AppRelease) : State
        data class Failed(val release: AppRelease?, val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    val currentVersion: String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0.0.0"

    /** Debug builds are signed with another key, so a release APK can't update them. */
    private val updatable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0

    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)

    /** What a check found. */
    enum class Outcome { UP_TO_DATE, AVAILABLE, FAILED, NOT_UPDATABLE }

    /** Looks for a newer version; at most every few hours unless [force] (the Settings button). */
    suspend fun check(force: Boolean = false): Outcome = withContext(Dispatchers.IO) {
        if (!updatable) return@withContext Outcome.NOT_UPDATABLE
        val now = System.currentTimeMillis()
        val release = if (!force && now - prefs.getLong(LAST_CHECK, 0) < CHECK_EVERY_MS) {
            cached()  // checked a short while ago: use what was found then
        } else {
            val fetched = runCatching {
                val request = Request.Builder().url(Releases.LATEST_URL).header("Accept", "application/vnd.github+json").build()
                http.newCall(request).execute().use { resp ->
                    check(resp.isSuccessful) { "HTTP ${resp.code}" }
                    Releases.parse(resp.body.string())
                }
            }.onFailure { Log.i(TAG, "Update check failed: ${it.message}") }
            // A failed check keeps what an earlier one found.
            if (fetched.isFailure) return@withContext Outcome.FAILED.also { show(cached()) }
            // A new release gets its APK a few minutes after it appears: until then, look again
            // at the next opening instead of waiting out the gap between checks.
            fetched.getOrNull()?.also { found ->
                prefs.edit().putLong(LAST_CHECK, now)
                    .putString(SEEN_VERSION, found.version).putString(SEEN_URL, found.apkUrl).putString(SEEN_SHA, found.sha256)
                    .apply()
            } ?: cached()
        }
        if (show(release)) Outcome.AVAILABLE else Outcome.UP_TO_DATE
    }

    /** Shows [release] on the banner when it is newer; true when it is. */
    private fun show(release: AppRelease?): Boolean {
        val newer = release != null && Releases.isNewer(release.version, currentVersion)
        val busy = _state.value is State.Downloading || _state.value is State.Installing
        if (!busy) _state.value = if (newer) State.Available(release!!) else State.Idle
        return newer
    }

    private fun cached(): AppRelease? {
        val version = prefs.getString(SEEN_VERSION, null) ?: return null
        val url = prefs.getString(SEEN_URL, null) ?: return null
        return AppRelease(version, url, prefs.getString(SEEN_SHA, null))
    }

    /** Downloads and installs [release]. Asks once for permission to install apps first. */
    suspend fun install(release: AppRelease) = withContext(Dispatchers.IO) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(settings)
            _state.value = State.Failed(release, "Allow Do-able to install apps, then tap Update again.")
            return@withContext
        }
        try {
            _state.value = State.Downloading(release, 0)
            val file = download(release)
            _state.value = State.Installing(release)
            commit(file)
        } catch (e: Exception) {
            Log.w(TAG, "Update failed", e)
            _state.value = State.Failed(release, "Update failed: ${e.message ?: "download error"}")
        }
    }

    private fun download(release: AppRelease): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "doable-${release.version}.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        http.newCall(Request.Builder().url(release.apkUrl).build()).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code}" }
            val total = resp.body.contentLength()
            resp.body.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var read = 0L
                    var last = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        read += n
                        val percent = if (total > 0) (read * 100 / total).toInt() else 0
                        if (percent != last) { last = percent; _state.value = State.Downloading(release, percent) }
                    }
                }
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        if (release.sha256 != null && !release.sha256.equals(sha, ignoreCase = true)) {
            file.delete()
            error("the download was damaged")
        }
        return file
    }

    private fun commit(file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("doable.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(context, id, Intent(context, InstallReceiver::class.java), flags)
            session.commit(pending.intentSender)
        }
    }

    /** The installer's answer; a failure shows on the banner (success restarts the app). */
    internal fun installFailed(message: String) {
        val release = (_state.value as? State.Installing)?.release
        _state.value = State.Failed(release, message)
    }

    companion object {
        private const val TAG = "AppUpdater"
        private const val LAST_CHECK = "last_check"
        private const val SEEN_VERSION = "seen_version"
        private const val SEEN_URL = "seen_url"
        private const val SEEN_SHA = "seen_sha"
        private const val CHECK_EVERY_MS = 15 * 60 * 1000L
    }
}

/** Receives the result of an update install from Android's package installer. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let(context::startActivity)
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "the installer refused it"
                val app = context.applicationContext as? com.michaelp.doable.DoableApp ?: return
                app.container.updater.installFailed(
                    if (status == PackageInstaller.STATUS_FAILURE_ABORTED) "Update cancelled." else "Update failed: $message",
                )
            }
        }
    }
}
