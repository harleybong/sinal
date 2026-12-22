package app.sinal

import android.app.SearchManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import java.text.Normalizer

/**
 * Busca global do Android por função, nos três idiomas, mais
 * o nome antigo para quem procura pelo nome de antes. Só
 * leitura, um resultado só com o nome real do app. Quem
 * decide indexar é o sistema e a busca do fabricante, sem
 * promessa de aparecer em toda gaveta.
 */
class SearchSuggestionProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val columns = arrayOf(
            BaseColumns._ID,
            SearchManager.SUGGEST_COLUMN_TEXT_1,
            SearchManager.SUGGEST_COLUMN_TEXT_2,
            SearchManager.SUGGEST_COLUMN_INTENT_ACTION,
            SearchManager.SUGGEST_COLUMN_INTENT_DATA,
        )
        val cursor = MatrixCursor(columns)
        val raw = selectionArgs?.firstOrNull()
            ?: uri.lastPathSegment
            ?: return cursor
        val query = normalize(raw)
        if (query.length < 2) return cursor
        val terms = listOf(
            "riva", "sinal", "gravador", "gravar", "gravacao",
            "microfone", "usb", "recorder", "record", "recording",
            "microphone", "grabador", "grabar", "grabacion",
            "microfono", "wav", "audio", "guitarra", "guitar",
        )
        if (terms.any { it.startsWith(query) || query.startsWith(it) }) {
            cursor.addRow(
                arrayOf<Any>(
                    1,
                    "Riva",
                    I18n.s(R.string.riva_search_hint),
                    "android.intent.action.VIEW",
                    "riva://abrir",
                ),
            )
        }
        return cursor
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .trim()

    override fun getType(uri: Uri): String =
        SearchManager.SUGGEST_MIME_TYPE

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        args: Array<out String>?,
    ): Int = 0
}
