package app.sinal

import android.content.Context
import android.os.Process
import android.util.Log

/**
 * Trilha persistente das etapas de uma gravação.
 *
 * Cada etapa é gravada de forma síncrona, com commit, porque o
 * objetivo é sobreviver à morte do processo. São poucas escritas
 * por gravação e nenhuma no caminho contínuo do áudio, fora a
 * primeira escrita de bloco, uma única vez.
 *
 * Se o processo morrer no meio, a abertura seguinte mostra a
 * última etapa alcançada. O tratador de exceção não tratada só
 * registra tipo e mensagem antes de repassar o crash para o
 * tratador anterior. Ele não engole nem esconde a falha.
 */
object RecordingTrace {

    data class Snapshot(
        val stage: String,
        val active: Boolean,
        val error: String,
        val acknowledged: Boolean,
        val updatedAt: Long,
        val history: String = "",
    )

    private const val PREFS = "sinal_trilha"
    private val lock = Any()
    private var installed = false
    private var appContext: Context? = null

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun install(ctx: Context) {
        synchronized(lock) {
            appContext = ctx.applicationContext
            if (installed) return
            installed = true
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                try {
                    val context = synchronized(lock) { appContext }
                    if (context != null) recordCrash(context, error)
                } catch (failure: Throwable) {
                    Log.e("Sinal", "Falha ao registrar crash", failure)
                } finally {
                    if (previous != null) {
                        previous.uncaughtException(thread, error)
                    } else {
                        Process.killProcess(Process.myPid())
                        kotlin.system.exitProcess(10)
                    }
                }
            }
        }
    }

    fun begin(ctx: Context) {
        write(
            ctx,
            "clique em Gravar",
            active = true,
            error = "",
            ack = false,
            history = "clique em Gravar",
        )
    }

    fun mark(ctx: Context, stage: String) {
        val current = snapshot(ctx)
        val history = appendHistory(current.history, stage)
        write(
            ctx,
            stage,
            active = true,
            error = current.error,
            ack = false,
            history = history,
        )
    }

    fun markClean(ctx: Context, stage: String) {
        val current = snapshot(ctx)
        write(
            ctx,
            stage,
            active = false,
            error = "",
            ack = true,
            history = appendHistory(current.history, stage),
        )
    }

    /** Falha tratada e mostrada na tela. Não vira aviso na abertura seguinte. */
    fun markFailed(ctx: Context, stage: String, error: Throwable) {
        val current = snapshot(ctx)
        write(
            ctx,
            stage,
            active = false,
            error = describe(error),
            ack = true,
            history = appendHistory(current.history, stage),
        )
    }

    fun markFailed(ctx: Context, stage: String, message: String) {
        val current = snapshot(ctx)
        write(
            ctx,
            stage,
            active = false,
            error = message,
            ack = true,
            history = appendHistory(current.history, stage),
        )
    }

    private fun recordCrash(ctx: Context, error: Throwable) {
        val current = snapshot(ctx)
        val stage = current.stage.ifBlank { "sem etapa de gravação registrada" }
        write(
            ctx,
            stage,
            active = current.active,
            error = describe(error),
            ack = false,
            history = appendHistory(current.history, "crash não tratado"),
        )
    }

    fun snapshot(ctx: Context): Snapshot {
        return try {
            val prefs = prefs(ctx)
            Snapshot(
                stage = prefs.getString("etapa", "") ?: "",
                active = prefs.getBoolean("ativa", false),
                error = prefs.getString("erro", "") ?: "",
                acknowledged = prefs.getBoolean("reconhecido", true),
                updatedAt = prefs.getLong("quando", 0L),
                history = prefs.getString("historico", "") ?: "",
            )
        } catch (failure: Throwable) {
            Log.e("Sinal", "Falha ao ler trilha de gravação", failure)
            Snapshot("", false, "", true, 0L)
        }
    }

    /**
     * Texto para o cartão de diagnóstico, ou null quando não há
     * nada pendente. Durante uma gravação viva neste processo a
     * trilha ativa é o estado normal e não vira aviso.
     */
    fun issueText(ctx: Context, currentlyRecording: Boolean): String? {
        if (currentlyRecording) return null
        val snap = snapshot(ctx)
        if (snap.stage.isBlank()) return null
        if (!snap.active && (snap.acknowledged || snap.error.isBlank())) {
            return null
        }
        val lines = mutableListOf<String>()
        if (snap.active) {
            lines.add(
                "A última gravação não terminou com fechamento limpo. " +
                    "Última etapa registrada: " + snap.stage + ".",
            )
        } else {
            lines.add(
                "O app fechou por uma falha não tratada. " +
                    "Última etapa registrada: " + snap.stage + ".",
            )
        }
        if (snap.history.isNotBlank()) {
            lines.add("Etapas registradas: " + snap.history + ".")
        }
        if (snap.error.isNotBlank()) lines.add(snap.error)
        lines.add(
            "Se havia arquivo temporário com áudio, ele foi " +
                "recuperado para a biblioteca quando deu.",
        )
        return lines.joinToString("\n")
    }

    fun acknowledge(ctx: Context) {
        val current = snapshot(ctx)
        write(
            ctx,
            current.stage,
            active = false,
            error = current.error,
            ack = true,
            history = current.history,
        )
    }

    private fun describe(error: Throwable): String =
        error.javaClass.simpleName + ": " +
            (error.message?.takeIf { it.isNotBlank() } ?: "sem mensagem")

    private fun appendHistory(history: String, stage: String): String {
        val parts = history.split(" > ").filter { it.isNotBlank() }
        if (parts.lastOrNull() == stage) return history
        return (parts + stage).takeLast(14).joinToString(" > ")
    }

    private fun write(
        ctx: Context,
        stage: String,
        active: Boolean,
        error: String,
        ack: Boolean,
        history: String,
    ) {
        try {
            synchronized(lock) {
                prefs(ctx).edit()
                    .putString("etapa", stage)
                    .putBoolean("ativa", active)
                    .putString("erro", error)
                    .putBoolean("reconhecido", ack)
                    .putLong("quando", System.currentTimeMillis())
                    .putString("historico", history)
                    .commit()
            }
        } catch (failure: Throwable) {
            Log.e("Sinal", "Falha ao gravar trilha de gravação", failure)
        }
    }
}
