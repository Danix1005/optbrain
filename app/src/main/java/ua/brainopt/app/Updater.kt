package ua.brainopt.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** Помилка з поясненням для користувача. */
class UpdateException(message: String) : IOException(message)

data class Release(val version: String, val notes: String, val apkUrl: String, val size: Long, val sha256: String?)

/** Оновлення з GitHub Releases: версія береться з тегу (v1.2), APK з вкладень релізу. */
class Updater(private val context: Context, private val repo: String = BuildConfig.UPDATE_REPO) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val dir get() = File(context.cacheDir, "updates").apply { mkdirs() }

    /** Останній реліз, якщо він новіший за встановлену версію, інакше null. */
    suspend fun check(): Release? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("https://api.github.com/repos/$repo/releases/latest")
            .header("Accept", "application/vnd.github+json").build()
        val body = http.newCall(req).execute().use {
            if (it.code == 404) return@withContext null // релізів ще немає
            if (!it.isSuccessful) throw UpdateException("GitHub відповів з помилкою (HTTP ${it.code}). Спробуйте пізніше.")
            it.body!!.string()
        }
        parse(JSONObject(body))?.takeIf { isNewer(it.version, BuildConfig.VERSION_NAME) }
    }

    private fun file(r: Release) = File(dir, "update-${r.version}.apk")

    /** Файл цього релізу, якщо його вже завантажено повністю. */
    suspend fun ready(r: Release): File? = withContext(Dispatchers.IO) { file(r).takeIf { it.length() == r.size && r.size > 0 && verify(it) == null } }

    suspend fun download(r: Release, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        dir.listFiles()?.forEach { it.delete() }
        val file = file(r)
        val digest = MessageDigest.getInstance("SHA-256")
        http.newCall(Request.Builder().url(r.apkUrl).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw UpdateException("Не вдалося завантажити оновлення (HTTP ${resp.code})")
            val body = resp.body!!
            val total = body.contentLength().takeIf { it > 0 } ?: r.size
            file.outputStream().use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); digest.update(buf, 0, n); done += n
                        if (total > 0) progress((done.toFloat() / total).coerceAtMost(1f))
                    }
                }
            }
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        if (r.sha256 != null && !r.sha256.equals(hex, true)) {
            file.delete(); throw UpdateException("Файл оновлення пошкоджено під час завантаження. Спробуйте ще раз.")
        }
        verify(file)?.let { file.delete(); throw UpdateException(it) }
        file
    }

    /** Перевіряє файл до встановлення, щоб пояснити проблему зрозуміліше, ніж системний інсталятор. */
    private fun verify(file: File): String? {
        val pm = context.packageManager
        // Android 9 і 10 читають підпис файлу лише зі старим прапорцем GET_SIGNATURES, хоча віддають його через новий signingInfo.
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES else 0
        val apk = pm.getPackageArchiveInfo(file.path, flags) ?: return "Завантажений файл не є додатком Android"
        if (apk.packageName != context.packageName)
            return "Оновлення з GitHub встановлюються лише в release-версію додатка"
        val mine = pm.getPackageInfo(context.packageName, flags)
        if (code(apk) <= code(mine)) return "У релізі на GitHub версія не новіша за встановлену"
        if (Build.VERSION.SDK_INT >= 28) {
            fun Array<Signature>?.names() = this?.map { it.toCharsString() }?.toSet().orEmpty()
            val now = mine.signingInfo?.apkContentsSigners.names()
            // Історія є лише в додатка з одним ключем. У ній видно, що новий ключ прийшов на зміну нашому.
            val past = apk.signingInfo?.takeIf { !it.hasMultipleSigners() }?.signingCertificateHistory.names()
            if (!sameSigner(now, apk.signingInfo?.apkContentsSigners.names(), past)) return "Оновлення підписане іншим ключем, тому Android його не встановить"
        }
        return null
    }

    private fun code(p: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()

    fun canInstall() = context.packageManager.canRequestPackageInstalls()

    fun openInstallPermission() = context.startActivity(
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

    fun install(file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    companion object {
        /**
         * Чи прийме Android оновлення з таким підписом: ключ той самий або новий, який підтверджено старим.
         * Якщо підпис прочитати не вдалося, не заважаємо: його однаково перевірить системний інсталятор.
         */
        fun sameSigner(installed: Set<String>, update: Set<String>, history: Set<String>) =
            installed.isEmpty() || update.isEmpty() || update == installed || installed.size == 1 && history.containsAll(installed)

        fun parse(o: JSONObject): Release? {
            if (o.optBoolean("draft") || o.optBoolean("prerelease")) return null
            val asset = o.optJSONArray("assets")?.objects()?.firstOrNull { it.str("name").endsWith(".apk", true) } ?: return null
            return Release(
                version = o.str("tag_name").trimStart('v', 'V'),
                notes = o.str("body").trim(),
                apkUrl = asset.str("browser_download_url"),
                size = asset.optLong("size"),
                sha256 = asset.str("digest").removePrefix("sha256:").takeIf { it.length == 64 },
            )
        }

        /** Порівнює версії за числами: 1.10 новіша за 1.9. */
        fun isNewer(candidate: String, current: String): Boolean {
            val a = candidate.split('.', '-').map { it.toIntOrNull() ?: 0 }
            val b = current.split('.', '-').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(a.size, b.size)) {
                val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
                if (d != 0) return d > 0
            }
            return false
        }
    }
}
