package app.sinal

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File

/**
 * Abre o instalador do sistema para o APK baixado da release.
 * Sem root não há instalação silenciosa: o Android pede sempre
 * a confirmação de quem usa.
 *
 * Padrão provado nos outros apps: o URI vai também no ClipData
 * do intent, porque só a bandeira de concessão não atravessa
 * para o processo do instalador em vários aparelhos. Sem
 * permissão de instalar, quem chama guarda o arquivo e retoma
 * ao voltar dos Ajustes, sem baixar de novo.
 */
object ApkInstaller {

    fun canInstall(activity: Activity): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            activity.packageManager.canRequestPackageInstalls()

    fun requestPermission(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        try {
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:" + activity.packageName)
                },
            )
        } catch (_: Exception) {
        }
    }

    fun installApk(activity: Activity, file: File): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        if (!canInstall(activity)) return false
        return try {
            val uri = Uri.parse(
                "content://" + activity.packageName +
                    ".fileprovider/update/" + file.name,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                clipData = ClipData.newUri(
                    activity.contentResolver,
                    file.name,
                    uri,
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val targets = activity.packageManager.queryIntentActivities(intent, 0)
            for (target in targets) {
                try {
                    activity.grantUriPermission(
                        target.activityInfo.packageName,
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                } catch (_: Exception) {
                }
            }
            activity.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
