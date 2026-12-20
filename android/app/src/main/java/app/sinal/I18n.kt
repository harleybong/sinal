package app.sinal

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * Idioma do Sinal: segue o sistema por padrão, com escolha manual
 * nos Ajustes guardada em preferência. Os textos vivem nos recursos
 * de strings em português, inglês e espanhol, com as mesmas chaves.
 */
object I18n {
    const val PREF = "idioma"
    const val SYSTEM = "sistema"

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = wrap(context.applicationContext)
    }

    fun stored(context: Context): String =
        context.getSharedPreferences("sinal", Context.MODE_PRIVATE)
            .getString(PREF, SYSTEM) ?: SYSTEM

    /** Contexto com o idioma escolhido aplicado, sem mexer no resto. */
    fun wrap(base: Context): Context {
        val choice = stored(base)
        if (choice == SYSTEM) return base
        val locale = Locale(choice)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLocales(android.os.LocaleList(locale))
        return base.createConfigurationContext(config)
    }

    fun refresh(context: Context) {
        appContext = wrap(context.applicationContext)
    }

    /** Texto localizado pelo recurso, com argumentos posicionais. */
    fun s(id: Int, vararg args: Any?): String {
        val context = appContext
            ?: return ""
        return try {
            if (args.isEmpty()) {
                context.getString(id)
            } else {
                context.getString(id, *args)
            }
        } catch (error: Throwable) {
            try {
                context.getString(id)
            } catch (ignored: Throwable) {
                ""
            }
        }
    }
}
