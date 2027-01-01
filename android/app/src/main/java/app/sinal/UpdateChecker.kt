package app.sinal

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Atualização automática pelo GitHub, preparada desde a
 * primeira versão: consulta a última release do próprio
 * repositório pela API pública, compara a versão no núcleo
 * Rust e, havendo nova, baixa o asset exato daquela versão com
 * progresso, confere tamanho e hash quando a API fornece o
 * digest e abre o instalador do sistema.
 *
 * A rede aqui só acontece na verificação de atualização e no
 * toque no Ko-fi, que abre o navegador. Sem rastreador.
 */
object UpdateChecker {

    private const val REPO = "harleybong/sinal"
    private const val LATEST_URL =
        "https://api.github.com/repos/" + REPO + "/releases/latest"
    private const val PREF_LAST_CHECK = "last_update_check"

    // A5: download cancelável ao sair da tela. Cancelar fecha a
    // conexão e o parcial é apagado, nunca vira instalável.
    @Volatile
    private var activeConnection: HttpURLConnection? = null

    @Volatile
    private var downloadCancelled = false

    fun cancelDownload() {
        downloadCancelled = true
        try {
            activeConnection?.disconnect()
        } catch (_: Throwable) {
        }
    }

    data class Release(
        val tag: String,
        val version: String,
        val apkUrl: String?,
        val apkName: String?,
        val apkSize: Long,
        val apkSha256: String?,
        val notes: String?,
    )

    sealed class CheckResult {
        data class Found(val release: Release) : CheckResult()
        data class Failed(val reason: String) : CheckResult()
    }

    fun latest(): CheckResult {
        var connection: HttpURLConnection? = null
        return try {
            val c = URL(LATEST_URL).openConnection() as HttpURLConnection
            connection = c
            c.requestMethod = "GET"
            c.instanceFollowRedirects = true
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty(
                "User-Agent",
                "Riva/" + BuildConfig.VERSION_NAME + " (Android)",
            )
            if (c.responseCode != 200) {
                return CheckResult.Failed(
                    I18n.s(R.string.s734) + c.responseCode +
                        I18n.s(R.string.s735),
                )
            }
            val body = c.inputStream.bufferedReader().use { it.readText() }
            val root = JSONObject(body)
            val tag = root.optString("tag_name").takeIf { it.isNotBlank() }
                ?: return CheckResult.Failed(
                    I18n.s(R.string.s736),
                )
            val version = tag.trimStart('v', 'V')
            val wanted = "riva-" + version + ".apk"
            val wantedOld = "sinal-" + version + ".apk"
            var apkUrl: String? = null
            var apkName: String? = null
            var apkSize = 0L
            var apkSha256: String? = null
            val assets = root.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val assetName = asset.optString("name")
                    if (assetName == wanted || assetName == wantedOld ||
                        (apkUrl == null && assetName.endsWith(".apk"))
                    ) {
                        apkName = assetName
                        apkUrl = asset.optString("browser_download_url")
                            .takeIf { it.startsWith("https://") }
                        apkSize = asset.optLong("size", 0L)
                        val digest = asset.optString("digest")
                        apkSha256 = digest
                            .removePrefix("sha256:")
                            .takeIf { digest.startsWith("sha256:") && it.length == 64 }
                        if (assetName == wanted || assetName == wantedOld) break
                    }
                }
            }
            CheckResult.Found(
                Release(
                    tag = tag,
                    version = version,
                    apkUrl = apkUrl,
                    apkName = apkName,
                    apkSize = apkSize,
                    apkSha256 = apkSha256,
                    notes = root.optString("body").takeIf { it.isNotBlank() },
                ),
            )
        } catch (e: Throwable) {
            CheckResult.Failed(
                I18n.s(R.string.s737) +
                    (e.message ?: I18n.s(R.string.s738)) + ".",
            )
        } finally {
            connection?.disconnect()
        }
    }

    fun isNewer(current: String, latest: String): Boolean =
        RustCore.isNewer(current, latest)

    /**
     * Baixa o APK da release com progresso. Erro sobe com motivo
     * em português, nada é engolido: quem chama mostra e oferece
     * tentar de novo. Arquivo parcial nunca vira instalável.
     */
    fun downloadApk(
        ctx: Context,
        release: Release,
        onProgress: (Int?) -> Unit,
    ): File {
        val url = release.apkUrl
            ?: throw IOException(
                I18n.s(R.string.s739),
            )
        val name = release.apkName ?: ("riva-" + release.version + ".apk")
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        val partial = File(dir, name + ".part")
        val out = File(dir, name)
        downloadCancelled = false
        val c = URL(url).openConnection() as HttpURLConnection
        activeConnection = c
        try {
            c.requestMethod = "GET"
            c.instanceFollowRedirects = true
            c.connectTimeout = 15_000
            c.readTimeout = 120_000
            c.setRequestProperty(
                "User-Agent",
                "Riva/" + BuildConfig.VERSION_NAME + " (Android)",
            )
            if (c.responseCode !in 200..299) {
                throw IOException(
                    I18n.s(R.string.s734) + c.responseCode +
                        I18n.s(R.string.s740),
                )
            }
            val total = if (release.apkSize > 0) {
                release.apkSize
            } else {
                c.contentLengthLong
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            var shown: Int? = null
            onProgress(null)
            c.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        if (downloadCancelled) {
                            throw IOException(I18n.s(R.string.s748))
                        }
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        copied += read
                        val percent = if (total > 0) {
                            ((copied * 100) / total).toInt().coerceIn(0, 100)
                        } else {
                            null
                        }
                        if (percent != shown) {
                            shown = percent
                            onProgress(percent)
                        }
                    }
                }
            }
            if (copied <= 0L) throw IOException(I18n.s(R.string.s741))
            if (release.apkSize > 0 && copied != release.apkSize) {
                throw IOException(
                    I18n.s(R.string.s742) + copied + I18n.s(R.string.s376) +
                        release.apkSize + I18n.s(R.string.s743),
                )
            }
            val expected = release.apkSha256
            if (expected != null) {
                val actual = digest.digest().joinToString("") {
                    String.format("%02x", it)
                }
                if (!actual.equals(expected, ignoreCase = true)) {
                    throw IOException(
                        I18n.s(R.string.s744) +
                            I18n.s(R.string.s745),
                    )
                }
            }
            if (out.exists() && !out.delete()) {
                throw IOException(I18n.s(R.string.s746))
            }
            if (!partial.renameTo(out)) {
                throw IOException(I18n.s(R.string.s747))
            }
            return out
        } catch (e: IOException) {
            partial.delete()
            throw e
        } catch (e: Throwable) {
            partial.delete()
            throw IOException(e.message ?: I18n.s(R.string.s748), e)
        } finally {
            if (activeConnection === c) activeConnection = null
            c.disconnect()
        }
    }

    fun checkedToday(ctx: Context): Boolean {
        val last = ctx.getSharedPreferences("sinal", Context.MODE_PRIVATE)
            .getLong(PREF_LAST_CHECK, 0L)
        return last > 0L &&
            System.currentTimeMillis() - last < 24L * 60 * 60 * 1000
    }

    fun markChecked(ctx: Context) {
        ctx.getSharedPreferences("sinal", Context.MODE_PRIVATE).edit()
            .putLong(PREF_LAST_CHECK, System.currentTimeMillis()).apply()
    }
}
