package party.biatch.shiyi.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val size: Long,
    val sha256: String,
    val changelog: String,
)

/**
 * 应用内更新，对接 GitHub Release（.github/workflows/build.yml 发布时附带 version.json）：
 * GET releases/latest/download/version.json → 比较 versionCode → 下载 apkUrl → 校验 sha256 与大小 → 调起系统安装。
 */
class UpdateManager(private val context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    val currentVersionCode: Long
        get() = PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))

    val currentVersionName: String
        get() = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    /** 有更新时返回新版本信息；已是最新或从未发布时返回 null。 */
    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(VERSION_URL).header("Cache-Control", "no-store").build()
        client.newCall(request).execute().use { response ->
            if (response.code == 404) return@use null // 还没有发布过 Release
            check(response.isSuccessful) { "更新服务器返回 ${response.code}" }
            val json = JSONObject(response.body?.string().orEmpty())
            val info = UpdateInfo(
                versionCode = json.getLong("versionCode"),
                versionName = json.optString("versionName"),
                apkUrl = json.getString("apkUrl"),
                size = json.optLong("size"),
                sha256 = json.optString("sha256").lowercase(),
                changelog = json.optString("changelog"),
            )
            require(info.apkUrl.startsWith(DOWNLOAD_PREFIX)) { "更新地址不属于拾忆的 GitHub Release" }
            info.takeIf { it.versionCode > currentVersionCode }
        }
    }

    /** 下载到 cacheDir/updates 并校验大小与 sha256；[onProgress] 为 0..1，大小未知时为 -1。 */
    suspend fun download(info: UpdateInfo, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        require(Regex("^[0-9a-f]{64}$").matches(info.sha256)) { "版本信息缺少有效的 sha256，已拒绝安装" }
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() } // 同一时间只保留一个更新包
        val target = File(dir, "shiyi-${info.versionCode}.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        client.newCall(Request.Builder().url(info.apkUrl).build()).execute().use { response ->
            check(response.isSuccessful) { "下载失败：HTTP ${response.code}" }
            val body = response.body ?: error("下载失败：空响应")
            val total = body.contentLength().takeIf { it > 0 } ?: info.size
            body.byteStream().use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var lastReported = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        done += read
                        val percent = if (total > 0) (done * 100 / total).toInt() else -1
                        if (percent != lastReported) { lastReported = percent; onProgress(if (total > 0) done.toFloat() / total else -1f) }
                    }
                }
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != info.sha256 || (info.size > 0 && target.length() != info.size)) {
            target.delete()
            error("安装包校验失败（sha256 不一致），已删除，请重试")
        }
        target
    }

    /** 是否还需要「安装未知应用」授权。 */
    fun needsInstallPermission(): Boolean = !context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings() {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun install(apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }

    companion object {
        const val REPO = "https://github.com/xiu14/shiyi"
        /** 最新 Release 附带的版本信息；GitHub 会 302 到实际文件，OkHttp 自动跟随。 */
        const val VERSION_URL = "$REPO/releases/latest/download/version.json"
        /** 安装包只接受本仓库 Release 里的文件。 */
        const val DOWNLOAD_PREFIX = "$REPO/releases/download/"
    }
}
