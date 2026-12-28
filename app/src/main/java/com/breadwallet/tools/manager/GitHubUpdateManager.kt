package com.breadwallet.tools.manager

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.breadwallet.BuildConfig
import com.breadwallet.R
import com.breadwallet.tools.threads.BRExecutor
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

object GitHubUpdateManager {
    private const val PREFS_NAME = "aetheris_updater_prefs"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_SKIPPED_TAG = "skipped_tag"
    private const val CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
    private const val RELEASES_API_URL =
        "https://api.github.com/repos/aetherischain/Aetheris-android/releases?per_page=10"
    private const val RELEASES_PAGE_URL =
        "https://github.com/aetherischain/Aetheris-android/releases"

    private val CHECK_IN_PROGRESS = AtomicBoolean(false)
    private val DOWNLOAD_IN_PROGRESS = AtomicBoolean(false)
    private val MAIN_HANDLER = Handler(Looper.getMainLooper())

    private val HTTP_CLIENT: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private data class ReleaseInfo(
        val tagName: String,
        val displayTitle: String,
        val releaseNotes: String,
        val htmlUrl: String,
        val apkDownloadUrl: String?,
        val apkFileName: String?,
        val apkSizeBytes: Long,
    )

    private data class ParsedVersion(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val stageRank: Int,
        val stageNumber: Int,
        val versionCodeHint: Long,
    ) : Comparable<ParsedVersion> {
        override fun compareTo(other: ParsedVersion): Int {
            if (versionCodeHint > 0 && other.versionCodeHint > 0 && versionCodeHint != other.versionCodeHint) {
                return versionCodeHint.compareTo(other.versionCodeHint)
            }
            if (major != other.major) return major.compareTo(other.major)
            if (minor != other.minor) return minor.compareTo(other.minor)
            if (patch != other.patch) return patch.compareTo(other.patch)
            if (stageRank != other.stageRank) return stageRank.compareTo(other.stageRank)
            return stageNumber.compareTo(other.stageNumber)
        }
    }

    @JvmStatic
    fun isEnabledForDevice(context: Context?): Boolean {
        if (!BuildConfig.ENABLE_GITHUB_UPDATER || context == null) return false
        return try {
            val pm = context.packageManager
            val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pm.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(context.packageName)
            }
            installer != "com.android.vending"
        } catch (_: Exception) {
            true
        }
    }

    @JvmStatic
    fun checkForUpdateIfDue(activity: Activity?) {
        if (activity == null || !isEnabledForDevice(activity)) return
        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        if (now - lastCheck < CHECK_INTERVAL_MS) return
        checkInternal(WeakReference(activity), manual = false)
    }

    @JvmStatic
    fun checkManually(activity: Activity?) {
        if (activity == null || activity.isFinishing || activity.isDestroyed) return
        if (!isEnabledForDevice(activity)) {
            Toast.makeText(activity, activity.getString(R.string.Update_managedByPlay), Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(activity, activity.getString(R.string.Update_checking), Toast.LENGTH_SHORT).show()
        checkInternal(WeakReference(activity), manual = true)
    }

    private fun checkInternal(activityRef: WeakReference<Activity>, manual: Boolean) {
        if (!CHECK_IN_PROGRESS.compareAndSet(false, true)) return

        BRExecutor.getInstance().forLightWeightBackgroundTasks().execute {
            try {
                val req = Request.Builder()
                    .url(RELEASES_API_URL)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "AetherisWallet-Android/${BuildConfig.VERSION_NAME}")
                    .get()
                    .build()

                var foundRelease: ReleaseInfo?
                HTTP_CLIENT.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        if (manual) {
                            postMessageToast(activityRef, R.string.Update_checkFailed)
                        }
                        return@execute
                    }
                    val body = resp.body?.string().orEmpty()
                    val ctx = activityRef.get() ?: return@execute
                    ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
                        .apply()

                    val array = JSONArray(body)
                    foundRelease = findBestNewerRelease(array)
                }

                MAIN_HANDLER.post {
                    val act = activityRef.get() ?: return@post
                    if (act.isFinishing || act.isDestroyed) return@post

                    val release = foundRelease
                    if (release == null) {
                        if (manual) {
                            Toast.makeText(
                                act,
                                act.getString(R.string.Update_upToDate, BuildConfig.VERSION_NAME),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        return@post
                    }

                    val prefs = act.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val skippedTag = prefs.getString(KEY_SKIPPED_TAG, "") ?: ""
                    if (!manual && release.tagName == skippedTag) {
                        return@post
                    }

                    showUpdatePrompt(act, release)
                }
            } catch (e: Exception) {
                Timber.d(e, "timber: GitHub update check failed")
                if (manual) {
                    postMessageToast(activityRef, R.string.Update_checkFailed)
                }
            } finally {
                CHECK_IN_PROGRESS.set(false)
            }
        }
    }

    private fun postMessageToast(activityRef: WeakReference<Activity>, resId: Int) {
        MAIN_HANDLER.post {
            val act = activityRef.get() ?: return@post
            if (!act.isFinishing && !act.isDestroyed) {
                Toast.makeText(act, act.getString(resId), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun findBestNewerRelease(array: JSONArray): ReleaseInfo? {
        val currentVersion = parseVersion(
            tag = BuildConfig.VERSION_NAME,
            name = BuildConfig.VERSION_NAME,
            body = "",
            versionCode = BuildConfig.VERSION_CODE.toLong()
        )

        var bestRelease: ReleaseInfo? = null
        var bestVersion = currentVersion

        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            if (obj.optBoolean("draft", false)) continue

            val tag = obj.optString("tag_name", "").trim()
            val name = obj.optString("name", tag).trim()
            val body = obj.optString("body", "").trim()
            val htmlUrl = obj.optString("html_url", RELEASES_PAGE_URL)

            val apkAsset = pickApkAsset(obj.optJSONArray("assets"))
            val apkUrl = apkAsset?.optString("browser_download_url", null)
            val apkName = apkAsset?.optString("name", null)
            val apkSize = apkAsset?.optLong("size", 0L) ?: 0L

            val candidateText = listOfNotNull(tag, name, apkName).joinToString(" ")
            val remoteVersion = parseVersion(
                tag = tag,
                name = candidateText,
                body = body,
                versionCode = -1L
            )

            if (remoteVersion > bestVersion) {
                bestVersion = remoteVersion
                val title = if (name.isNotEmpty()) name else tag
                bestRelease = ReleaseInfo(
                    tagName = tag.ifEmpty { title },
                    displayTitle = title,
                    releaseNotes = body,
                    htmlUrl = htmlUrl,
                    apkDownloadUrl = apkUrl,
                    apkFileName = apkName,
                    apkSizeBytes = apkSize
                )
            }
        }

        return bestRelease
    }

    private fun pickApkAsset(assets: JSONArray?): JSONObject? {
        if (assets == null) return null
        val wantTestnet = BuildConfig.AETHERIS_TESTNET
        var fallback: JSONObject? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            val lower = name.lowercase(Locale.US)
            if (!lower.endsWith(".apk")) continue
            if (lower.contains("unsigned")) continue
            val isTestnetAsset = lower.contains("testnet")
            if (isTestnetAsset != wantTestnet) continue
            if (lower.contains("latest") || lower.contains("aetheriswallet")) {
                return asset
            }
            if (fallback == null) fallback = asset
        }
        return fallback
    }

    private fun parseVersion(tag: String, name: String, body: String, versionCode: Long): ParsedVersion {
        val combined = "$tag $name".trim()
        val lower = combined.lowercase(Locale.US)

        var codeHint = versionCode
        if (codeHint <= 0) {
            val codeMatcher = Pattern.compile("(?:versioncode|build)[:=\\s]+(\\d{7,10})", Pattern.CASE_INSENSITIVE).matcher(body)
            if (codeMatcher.find()) {
                codeHint = codeMatcher.group(1)?.toLongOrNull() ?: -1L
            } else {
                val fnCodeMatcher = Pattern.compile("\\((\\d{8})\\)").matcher(combined)
                if (fnCodeMatcher.find()) {
                    codeHint = fnCodeMatcher.group(1)?.toLongOrNull() ?: -1L
                }
            }
        }

        val semverMatcher = Pattern.compile("(\\d+)\\.(\\d+)\\.(\\d+)").matcher(lower)
        var major = 1
        var minor = 0
        var patch = 1
        if (semverMatcher.find()) {
            major = semverMatcher.group(1)?.toIntOrNull() ?: 1
            minor = semverMatcher.group(2)?.toIntOrNull() ?: 0
            patch = semverMatcher.group(3)?.toIntOrNull() ?: 1
        }

        var stageRank = 3
        var stageNumber = Int.MAX_VALUE
        val betaMatcher = Pattern.compile("(?:beta|b)[\\s._-]*(\\d+)", Pattern.CASE_INSENSITIVE).matcher(lower)
        val rcMatcher = Pattern.compile("rc[\\s._-]*(\\d+)", Pattern.CASE_INSENSITIVE).matcher(lower)
        val alphaMatcher = Pattern.compile("(?:alpha|a)[\\s._-]*(\\d+)", Pattern.CASE_INSENSITIVE).matcher(lower)

        if (betaMatcher.find()) {
            stageRank = 1
            stageNumber = betaMatcher.group(1)?.toIntOrNull() ?: 0
        } else if (rcMatcher.find()) {
            stageRank = 2
            stageNumber = rcMatcher.group(1)?.toIntOrNull() ?: 0
        } else if (alphaMatcher.find()) {
            stageRank = 0
            stageNumber = alphaMatcher.group(1)?.toIntOrNull() ?: 0
        }

        return ParsedVersion(major, minor, patch, stageRank, stageNumber, codeHint)
    }

    private fun showUpdatePrompt(activity: Activity, release: ReleaseInfo) {
        if (activity.isFinishing || activity.isDestroyed) return

        val notesPreview = if (release.releaseNotes.length > 360) {
            release.releaseNotes.substring(0, 360).trim() + "…"
        } else {
            release.releaseNotes.trim()
        }

        val message = buildString {
            append(
                activity.getString(
                    R.string.Update_availableMessage,
                    release.displayTitle,
                    BuildConfig.VERSION_NAME
                )
            )
            if (notesPreview.isNotEmpty()) {
                append("\n\n").append(notesPreview)
            }
        }

        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.Update_availableTitle))
            .setMessage(message)
            .setPositiveButton(activity.getString(R.string.Update_updateNow)) { _, _ ->
                if (!release.apkDownloadUrl.isNullOrEmpty()) {
                    startDownloadOrRequestPermission(activity, release)
                } else {
                    openBrowserUrl(activity, release.htmlUrl)
                }
            }
            .setNegativeButton(activity.getString(R.string.Update_later)) { d, _ -> d.dismiss() }
            .setNeutralButton(activity.getString(R.string.Update_skipVersion)) { _, _ ->
                activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_SKIPPED_TAG, release.tagName)
                    .apply()
            }
            .show()
    }

    private fun startDownloadOrRequestPermission(activity: Activity, release: ReleaseInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.Update_permissionTitle))
                .setMessage(activity.getString(R.string.Update_permissionMessage))
                .setPositiveButton(activity.getString(R.string.Button_settings)) { _, _ ->
                    try {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + activity.packageName)
                        )
                        activity.startActivity(intent)
                    } catch (_: Exception) {
                        openBrowserUrl(activity, release.htmlUrl)
                    }
                }
                .setNegativeButton(activity.getString(R.string.Update_openBrowser)) { _, _ ->
                    openBrowserUrl(activity, release.htmlUrl)
                }
                .show()
            return
        }
        downloadAndInstallApk(activity, release)
    }

    private fun downloadAndInstallApk(activity: Activity, release: ReleaseInfo) {
        val url = release.apkDownloadUrl ?: return
        if (!DOWNLOAD_IN_PROGRESS.compareAndSet(false, true)) return

        val pad = (18 * activity.resources.displayMetrics.density).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
        }
        val statusView = TextView(activity).apply {
            text = activity.getString(R.string.Update_downloading, 0)
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = release.apkSizeBytes <= 0L
            max = 100
            progress = 0
        }
        container.addView(statusView)
        container.addView(progressBar)

        var activeCall: Call? = null
        val cancelled = AtomicBoolean(false)

        val progressDialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.Update_downloadingTitle))
            .setView(container)
            .setCancelable(false)
            .setNegativeButton(activity.getString(R.string.Button_cancel)) { d, _ ->
                cancelled.set(true)
                activeCall?.cancel()
                d.dismiss()
            }
            .create()
        progressDialog.show()

        val activityRef = WeakReference(activity)
        val appContext = activity.applicationContext

        BRExecutor.getInstance().forBackgroundTasks().execute {
            val updatesDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(updatesDir, "aetheris-update.apk")
            if (outFile.exists()) outFile.delete()

            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "AetherisWallet-Android/${BuildConfig.VERSION_NAME}")
                    .get()
                    .build()
                val call = HTTP_CLIENT.newCall(req)
                activeCall = call

                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP " + resp.code)
                    }
                    val body = resp.body ?: throw IllegalStateException("Empty body")
                    val totalBytes = if (body.contentLength() > 0L) body.contentLength() else release.apkSizeBytes

                    body.byteStream().use { input ->
                        FileOutputStream(outFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            var downloaded = 0L
                            var lastPct = -1
                            while (true) {
                                if (cancelled.get()) throw InterruptedException("Cancelled")
                                val read = input.read(buf)
                                if (read == -1) break
                                output.write(buf, 0, read)
                                downloaded += read
                                if (totalBytes > 0L) {
                                    val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        MAIN_HANDLER.post {
                                            val act = activityRef.get()
                                            if (act != null && !act.isFinishing && !act.isDestroyed) {
                                                progressBar.isIndeterminate = false
                                                progressBar.progress = pct
                                                statusView.text = act.getString(R.string.Update_downloading, pct)
                                            }
                                        }
                                    }
                                }
                            }
                            output.flush()
                        }
                    }
                }

                val pkgInfo: PackageInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appContext.packageManager.getPackageArchiveInfo(
                        outFile.absolutePath,
                        PackageManager.PackageInfoFlags.of(0)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    appContext.packageManager.getPackageArchiveInfo(outFile.absolutePath, 0)
                }

                if (pkgInfo == null || pkgInfo.packageName != appContext.packageName) {
                    throw IllegalStateException("Invalid APK package")
                }

                MAIN_HANDLER.post {
                    if (progressDialog.isShowing) progressDialog.dismiss()
                    val act = activityRef.get() ?: return@post
                    if (!act.isFinishing && !act.isDestroyed) {
                        launchApkInstaller(act, outFile)
                    }
                }
            } catch (e: Exception) {
                Timber.e(e, "timber: update download/install failed")
                outFile.delete()
                MAIN_HANDLER.post {
                    if (progressDialog.isShowing) progressDialog.dismiss()
                    if (!cancelled.get()) {
                        val act = activityRef.get()
                        if (act != null && !act.isFinishing && !act.isDestroyed) {
                            AlertDialog.Builder(act)
                                .setTitle(act.getString(R.string.Alert_error))
                                .setMessage(act.getString(R.string.Update_downloadFailed))
                                .setPositiveButton(act.getString(R.string.Update_openBrowser)) { _, _ ->
                                    openBrowserUrl(act, release.htmlUrl)
                                }
                                .setNegativeButton(act.getString(R.string.Button_cancel), null)
                                .show()
                        }
                    }
                }
            } finally {
                DOWNLOAD_IN_PROGRESS.set(false)
            }
        }
    }

    private fun launchApkInstaller(activity: Activity, apkFile: File) {
        val apkUri: Uri = FileProvider.getUriForFile(
            activity,
            activity.packageName + ".fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(intent)
    }

    private fun openBrowserUrl(activity: Activity, url: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Timber.e(e, "timber: failed opening release url")
        }
    }
}
