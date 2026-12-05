package com.vw.mib3.launcher.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.vw.mib3.launcher.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class ReleaseInfo(
    val tagName: String,
    val remoteVersionCode: Int,
    val downloadUrl: String,
    val releaseNotes: String
)

sealed class UpdateStatus {
    data object Idle : UpdateStatus()
    data object Checking : UpdateStatus()
    data class UpToDate(val currentVersion: String) : UpdateStatus()
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateStatus()
    data class Downloading(val release: ReleaseInfo, val progress: Float) : UpdateStatus()
    data class ReadyToInstall(val apkFile: File, val release: ReleaseInfo) : UpdateStatus()
    data class Error(val message: String) : UpdateStatus()
}

/**
 * Checks GitHub Releases (`https://api.github.com/repos/{owner}/{repo}/releases/latest`),
 * compares the remote versionCode against BuildConfig.VERSION_CODE, downloads `vw-mib3-launcher.apk`,
 * and launches the in-place Android installer using FileProvider (preserving user data when signed
 * with the persistent keystore).
 */
class GitHubReleaseUpdater(private val context: Context) {

    companion object {
        private const val TARGET_ASSET_NAME = "vw-mib3-launcher.apk"
        private val VERSION_CODE_TAG_REGEX = Regex("""(\d+)\s*$""")
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val _status = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    val status: StateFlow<UpdateStatus> = _status.asStateFlow()

    suspend fun checkForUpdates(owner: String, repo: String) {
        val cleanOwner = owner.trim()
        val cleanRepo = repo.trim()
        if (cleanOwner.isBlank() || cleanRepo.isBlank()) {
            _status.value = UpdateStatus.Error("Configura OWNER y REPO de GitHub")
            return
        }

        _status.value = UpdateStatus.Checking
        withContext(Dispatchers.IO) {
            try {
                val url = "https://api.github.com/repos/$cleanOwner/$cleanRepo/releases/latest"
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "VW-MIB3-Launcher/${BuildConfig.VERSION_NAME}")
                    .build()

                client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        _status.value = UpdateStatus.Error("GitHub HTTP ${resp.code} (verifica OWNER/REPO y Releases)")
                        return@withContext
                    }

                    val json = JSONObject(resp.body?.string().orEmpty())
                    val tagName = json.optString("tag_name", "")
                    val notes = json.optString("body", "")
                    val assets = json.optJSONArray("assets")

                    var downloadUrl: String? = null
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val asset = assets.optJSONObject(i) ?: continue
                            val name = asset.optString("name", "")
                            val browserUrl = asset.optString("browser_download_url", "")
                            if (name.equals(TARGET_ASSET_NAME, ignoreCase = true) && browserUrl.isNotBlank()) {
                                downloadUrl = browserUrl
                                break
                            }
                            if (downloadUrl == null && name.endsWith(".apk", ignoreCase = true) && browserUrl.isNotBlank()) {
                                downloadUrl = browserUrl
                            }
                        }
                    }

                    if (downloadUrl.isNullOrBlank()) {
                        _status.value = UpdateStatus.Error("El release $tagName no contiene $TARGET_ASSET_NAME")
                        return@withContext
                    }

                    val remoteCode = parseRemoteVersionCode(tagName, notes)
                    if (remoteCode > BuildConfig.VERSION_CODE) {
                        _status.value = UpdateStatus.UpdateAvailable(
                            ReleaseInfo(
                                tagName = tagName.ifBlank { "v1.0.$remoteCode" },
                                remoteVersionCode = remoteCode,
                                downloadUrl = downloadUrl,
                                releaseNotes = notes
                            )
                        )
                    } else {
                        _status.value = UpdateStatus.UpToDate("v${BuildConfig.VERSION_NAME} (código ${BuildConfig.VERSION_CODE})")
                    }
                }
            } catch (e: Exception) {
                _status.value = UpdateStatus.Error("Error de red: ${e.localizedMessage ?: "sin conexión"}")
            }
        }
    }

    suspend fun downloadAndInstall(release: ReleaseInfo): File? {
        _status.value = UpdateStatus.Downloading(release, 0f)
        return withContext(Dispatchers.IO) {
            try {
                val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
                val apkFile = File(updatesDir, TARGET_ASSET_NAME)
                val tempFile = File(updatesDir, "$TARGET_ASSET_NAME.part")

                val request = Request.Builder()
                    .url(release.downloadUrl)
                    .header("User-Agent", "VW-MIB3-Launcher/${BuildConfig.VERSION_NAME}")
                    .build()

                client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        _status.value = UpdateStatus.Error("Error descargando APK (HTTP ${resp.code})")
                        return@withContext null
                    }
                    val body = resp.body ?: run {
                        _status.value = UpdateStatus.Error("Respuesta vacía al descargar APK")
                        return@withContext null
                    }
                    val totalBytes = body.contentLength()
                    body.byteStream().use { input ->
                        tempFile.outputStream().use { output ->
                            val buffer = ByteArray(16 * 1024)
                            var downloaded = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                if (totalBytes > 0L) {
                                    val progress = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                    _status.value = UpdateStatus.Downloading(release, progress)
                                }
                            }
                        }
                    }
                }

                if (apkFile.exists()) apkFile.delete()
                if (!tempFile.renameTo(apkFile)) {
                    _status.value = UpdateStatus.Error("No se pudo guardar el archivo APK")
                    return@withContext null
                }

                _status.value = UpdateStatus.ReadyToInstall(apkFile, release)
                apkFile
            } catch (e: Exception) {
                _status.value = UpdateStatus.Error("Error al descargar: ${e.localizedMessage ?: "desconocido"}")
                null
            }
        }
    }

    /**
     * Launches Android's package installer via FileProvider with FLAG_GRANT_READ_URI_PERMISSION.
     * On Android 8–10, opens "Install unknown apps" permission screen first if not yet granted.
     */
    fun launchInstaller(apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(permIntent)
            return false
        }

        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return true
    }

    private fun parseRemoteVersionCode(tagName: String, notes: String): Int {
        // Prefer explicit "versionCode: N" in release notes, else trailing build number in tag v1.0.N
        val notesMatch = Regex("""versionCode\s*[:=]\s*(\d+)""", RegexOption.IGNORE_CASE).find(notes)
        if (notesMatch != null) {
            return notesMatch.groupValues[1].toIntOrNull() ?: 0
        }
        return VERSION_CODE_TAG_REGEX.find(tagName)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }
}
