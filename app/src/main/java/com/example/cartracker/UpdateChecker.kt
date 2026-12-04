package com.example.cartracker

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.regex.Pattern
import kotlin.concurrent.thread

/**
 * 检查 GitHub 上是否有更新的版本，并在应用内下载、直接拉起系统安装器。
 *
 * 版本比较：CI 会把发布标签写进 versionName（如 v26.12.1），标签数字更大即为新版本。
 * 没有标签版本的旧包（versionName=0.2 之类）退化为比较 Release 发布时间与构建时间。
 */
object UpdateChecker {
    private const val TAG = "UpdateChecker"
    private const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/yg070520/encore-gps-uploader/releases/latest"
    private const val PUBLISH_TOLERANCE_MS = 15L * 60L * 1000L
    private const val VERSION_PATTERN = "^[vV]?\\d+(\\.\\d+)*$"

    @Volatile
    private var checked = false
    private var pendingApk: File? = null
    private val main = Handler(Looper.getMainLooper())
    private val versionRegex = Pattern.compile(VERSION_PATTERN)

    fun check(activity: Activity) {
        if (checked) return
        checked = true
        thread(name = "update-check") {
            var connection: HttpURLConnection? = null
            try {
                val url = URL(LATEST_RELEASE_URL)
                connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "cartracker-android")
                }

                val code = connection.responseCode
                if (code != HttpURLConnection.HTTP_OK) {
                    checked = false
                    Log.w(TAG, "GitHub release check returned HTTP $code")
                    return@thread
                }

                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val release = JSONObject(body)
                val tag = release.optString("tag_name", "")
                val htmlUrl = release.optString("html_url", "")
                val notes = release.optString("body", "")
                val downloadUrl = findApkUrl(release)
                var publishedMs = parseTime(release.optString("published_at", ""))
                if (publishedMs <= 0) publishedMs = parseTime(release.optString("created_at", ""))

                val currentVersion = BuildConfig.VERSION_NAME
                val newer = if (isComparable(tag) && isComparable(currentVersion)) {
                    val result = isNewer(tag, currentVersion)
                    Log.i(TAG, "Release $tag vs installed $currentVersion -> newer=$result")
                    result
                } else {
                    val result = publishedMs > 0 &&
                        publishedMs > BuildConfig.BUILD_TIME + PUBLISH_TOLERANCE_MS
                    Log.i(
                        TAG,
                        "Release $tag published $publishedMs, build ${BuildConfig.BUILD_TIME} -> newer=$result"
                    )
                    result
                }
                if (!newer) return@thread

                val message = if (notes.isBlank()) "发现新版本 $tag" else notes
                val targetUrl = if (downloadUrl.isEmpty()) htmlUrl else downloadUrl
                main.post {
                    if (!activity.isFinishing) {
                        AlertDialog.Builder(activity)
                            .setTitle("发现新版本 $tag")
                            .setMessage(message)
                            .setPositiveButton("立即更新") { _, _ ->
                                if (downloadUrl.isEmpty()) openUrl(activity, targetUrl)
                                else downloadAndInstall(activity, downloadUrl, tag)
                            }
                            .setNegativeButton("以后再说", null)
                            .setCancelable(true)
                            .show()
                    }
                }
            } catch (e: Exception) {
                checked = false
                Log.w(TAG, "Release check failed", e)
            } finally {
                connection?.disconnect()
            }
        }
    }

    /** 从设置页返回后自动继续安装 */
    fun onResume(activity: Activity) {
        pendingApk?.let { install(activity, it) }
    }

    private fun findApkUrl(release: JSONObject): String {
        val assets: JSONArray = release.optJSONArray("assets") ?: return ""
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            if (name.endsWith(".apk")) return asset.optString("browser_download_url", "")
        }
        return ""
    }

    private fun isComparable(version: String?): Boolean =
        version != null && versionRegex.matcher(version.trim()).matches()

    private fun isNewer(latest: String, current: String): Boolean {
        val a = parseVersion(latest)
        val b = parseVersion(current)
        for (i in a.indices) {
            if (a[i] > b[i]) return true
            if (a[i] < b[i]) return false
        }
        return false
    }

    private fun parseVersion(version: String): IntArray {
        val result = IntArray(4)
        val cleaned = version.trim().replaceFirst("^[vV]".toRegex(), "")
        cleaned.split(".").take(4).forEachIndexed { index, part ->
            val digits = part.filter { it.isDigit() }
            if (digits.isEmpty()) return@forEachIndexed
            result[index] = digits.toIntOrNull() ?: 0
        }
        return result
    }

    private fun parseTime(value: String?): Long {
        val text = value?.trim().orEmpty()
        if (text.length < 19) return -1L
        return try {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            val base = text.substring(0, 19)
            if (text.endsWith("Z")) {
                format.timeZone = TimeZone.getTimeZone("UTC")
                return format.parse(base)?.time ?: -1L
            }
            var offsetIndex = -1
            for (i in 19 until text.length) {
                val c = text[i]
                if (c == '+' || c == '-') {
                    offsetIndex = i
                    break
                }
            }
            if (offsetIndex > 0 && text.length >= offsetIndex + 6) {
                val sign = if (text[offsetIndex] == '-') -1 else 1
                val hours = text.substring(offsetIndex + 1, offsetIndex + 3).toInt()
                val minutes = text.substring(offsetIndex + 4, offsetIndex + 6).toInt()
                format.timeZone = TimeZone.getTimeZone("UTC")
                val utc = format.parse(base)?.time ?: return -1L
                utc - sign * (hours * 60L + minutes) * 60000L
            } else {
                format.parse(base)?.time ?: -1L
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot parse release time: $text", e)
            -1L
        }
    }

    private fun openUrl(activity: Activity, url: String) {
        if (url.isEmpty()) return
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Log.w(TAG, "Cannot open update URL", e)
        }
    }

    private fun downloadAndInstall(activity: Activity, url: String, tag: String) {
        val progress = ProgressDialog(activity).apply {
            setTitle("正在下载 $tag")
            setMessage("准备下载…")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            max = 100
            setCancelable(false)
            show()
        }

        thread(name = "apk-download") {
            var result: File? = null
            var error: String? = null
            var connection: HttpURLConnection? = null
            try {
                val dir = ApkFileProvider.apkDir(activity)
                if (!dir.exists() && !dir.mkdirs()) throw java.io.IOException("无法创建下载目录")
                dir.listFiles()?.forEach { it.delete() }
                val target = File(dir, "cartracker$tag.apk")

                connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15000
                    readTimeout = 30000
                    setRequestProperty("User-Agent", "cartracker-android")
                }
                val code = connection.responseCode
                if (code != HttpURLConnection.HTTP_OK) throw java.io.IOException("HTTP $code")
                val total = connection.contentLength
                connection.inputStream.use { input ->
                    FileOutputStream(target).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var downloaded = 0L
                        var lastPercent = -1
                        while (true) {
                            val count = input.read(buffer)
                            if (count <= 0) break
                            output.write(buffer, 0, count)
                            downloaded += count
                            if (total > 0) {
                                val percent = (downloaded * 100L / total).toInt()
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    main.post {
                                        if (progress.isShowing) {
                                            progress.progress = percent
                                            progress.setMessage("$percent%")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                result = target
                Log.i(TAG, "APK downloaded to $target")
            } catch (e: Exception) {
                error = e.message
                Log.w(TAG, "APK download failed", e)
            } finally {
                connection?.disconnect()
            }

            val file = result
            val message = error
            main.post {
                progress.dismiss()
                if (file == null) {
                    Toast.makeText(activity, "下载失败：$message", Toast.LENGTH_LONG).show()
                } else {
                    pendingApk = file
                    install(activity, file)
                }
            }
        }
    }

    private fun install(activity: Activity, apk: File) {
        if (!apk.exists()) return
        try {
            val uri = ApkFileProvider.uriFor(apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
            pendingApk = null
        } catch (e: Exception) {
            Log.w(TAG, "Cannot start installer", e)
            Toast.makeText(activity, "无法启动安装器：${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
