package app.sinal

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Entrega arquivos do Riva a outros apps só quando quem usa
 * toca em compartilhar ou quando o instalador abre a
 * atualização baixada. Provedor próprio, sem biblioteca extra:
 * serve o APK da pasta update do cache e os WAV da biblioteca,
 * nada além disso.
 */
class SinalFileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun fileFor(uri: Uri): File {
        val ctx = context ?: throw FileNotFoundException(I18n.s(R.string.s730))
        val segments = uri.pathSegments
        if (segments.size != 2) throw FileNotFoundException(I18n.s(R.string.s731))
        val area = segments[0]
        val name = segments[1]
        if (name.contains("/") || name.contains("..")) {
            throw FileNotFoundException(I18n.s(R.string.s731))
        }
        val file = when (area) {
            "update" -> File(File(ctx.cacheDir, "update"), name)
            "recordings" -> {
                val current = File(RecordingStore.directory(ctx), name)
                if (current.isFile) {
                    current
                } else {
                    // Gravação da época do nome antigo continua
                    // compartilhável na pasta velha.
                    val old = RecordingStore.directory(ctx)
                        .parentFile?.let { File(File(it, "Sinal"), name) }
                    old ?: current
                }
            }
            else -> throw FileNotFoundException(I18n.s(R.string.s732))
        }
        if (!file.isFile) throw FileNotFoundException(name)
        return file
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException(I18n.s(R.string.s733))
        return ParcelFileDescriptor.open(
            fileFor(uri),
            ParcelFileDescriptor.MODE_READ_ONLY,
        )
    }

    override fun getType(uri: Uri): String {
        val name = uri.lastPathSegment?.lowercase() ?: ""
        return when {
            name.endsWith(".apk") -> "application/vnd.android.package-archive"
            name.endsWith(".wav") -> "audio/x-wav"
            else -> "application/octet-stream"
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val file = fileFor(uri)
        val cols = projection ?: arrayOf(
            OpenableColumns.DISPLAY_NAME,
            OpenableColumns.SIZE,
        )
        val cursor = MatrixCursor(cols)
        val row = cols.map { col ->
            when (col) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }.toTypedArray()
        cursor.addRow(row)
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        args: Array<out String>?,
    ): Int = 0
}
