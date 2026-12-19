package app.sinal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log

/**
 * Serviço em primeiro plano do tipo microfone, compartilhado
 * pela gravação e pelo retorno de áudio. É ele que mantém os
 * dois vivos com a tela apagada ou outro app na frente, com
 * notificação visível e ações próprias para cada um. A
 * captura em si mora no AudioEngine, no mesmo processo.
 * Parar a gravação não desliga o retorno ligado, e desligar
 * o retorno não para a gravação: o serviço só fecha quando
 * nenhum dos dois precisa dele. A faixa guia toca pelo
 * motor junto com a gravação e para junto com ela, inclusive
 * pela ação de parar desta notificação, sem precisar de
 * ação própria aqui.
 *
 * Ordem conforme a documentação oficial do Android 14 em
 * diante: permissão RECORD_AUDIO concedida e tela visível ao
 * criar o serviço, tipo microphone declarado no manifesto com
 * FOREGROUND_SERVICE_MICROPHONE, e startForeground chamado
 * logo na partida, antes de começar o arquivo. O monitor de
 * nível já aberto não muda essa ordem: ele só confirma a
 * entrada e alimenta o medidor, a gravação começa depois que
 * o serviço subiu.
 *
 * Nenhuma partida ou parada aqui derruba o app. Falha vira
 * diagnóstico na tela e a tela oferece gravar direto com o
 * app aberto.
 */
class RecordingService : Service(), AudioEngine.Listener {

    // Guardas da partida. O serviço só pode se mandar parar
    // depois que o primeiro plano subiu. Sem isso, um estado
    // inicial "não gravando" encerrava o serviço ainda no
    // onCreate, antes do onStartCommand, e o Android matava o
    // processo com ForegroundServiceDidNotStartInTimeException
    // mesmo com o arquivo já criado. Causa provada pela
    // captura do Harley na v0.1.3 em 19/12/2026.
    private var foregroundStarted = false
    private var recordingStarted = false
    private var returnStarted = false
    private var listenerRegistered = false

    override fun onCreate() {
        super.onCreate()
        RecordingTrace.install(this)
        try {
            // Sem addListener aqui de propósito: o ouvinte só
            // entra depois do primeiro plano e da gravação
            // começada, para o estado inicial não gravando
            // nunca encerrar o serviço antes da hora.
            AudioEngine.init(this)
        } catch (failure: Throwable) {
            AudioEngine.reportServiceFailure(
                "criar serviço de gravação e retorno",
                failure,
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            handleStartCommand(intent)
        } catch (failure: Throwable) {
            // Se o primeiro plano não subiu, a gravação não começa
            // e a tela mostra o motivo com o caminho direto. Se já
            // estava gravando, o arquivo é fechado pelo motor.
            val state = AudioEngine.state()
            if (state.recording) {
                AudioEngine.stopRecording(
                    "O serviço falhou e o arquivo foi fechado " +
                        "até onde deu.",
                )
            }
            if (!state.recording && !state.monitorEnabled) {
                AudioEngine.reportServiceFailure(
                    "partida do serviço de gravação e retorno",
                    failure,
                )
            } else {
                Log.e("Sinal", "Falha no serviço compartilhado", failure)
            }
            val after = AudioEngine.state()
            if (!after.recording && !after.monitorEnabled) {
                closeAfterForeground()
            } else {
                updateNotification()
            }
        }
        return START_NOT_STICKY
    }

    private fun handleStartCommand(intent: Intent?) {
        when (intent?.action) {
            ACTION_STOP -> {
                // Parada explícita também respeita a ordem: se
                // este comando chegou por startForegroundService
                // e o primeiro plano ainda não subiu, ele sobe
                // antes de qualquer encerramento. Parar a
                // gravação não desliga o retorno ligado.
                ensureForeground(traceRecording = true)
                AudioEngine.stopRecording()
                recordingStarted = false
                if (AudioEngine.state().monitorEnabled) {
                    returnStarted = true
                    registerListener()
                    updateNotification()
                } else {
                    closeAfterForeground()
                }
            }
            ACTION_STOP_RETURN -> {
                ensureForeground(traceRecording = false)
                AudioEngine.setMonitorEnabled(false)
                returnStarted = false
                if (AudioEngine.state().recording) {
                    registerListener()
                    updateNotification()
                } else {
                    closeAfterForeground()
                }
            }
            ACTION_START_RETURN -> {
                // Retorno em segundo plano: primeiro plano logo
                // na partida, antes do ouvinte, com o app
                // visível como manda a permissão de microfone
                // em uso. Sem entrada ainda, fica ligado
                // esperando e a reconexão retoma sozinha.
                ensureForeground(traceRecording = false)
                returnStarted = true
                registerListener()
                AudioEngine.refreshDevices()
                val state = AudioEngine.state()
                val sourceReady = when (state.monitorSource) {
                    2 -> state.secondMonitoring &&
                        state.secondRoutedVerified
                    3 -> (state.monitoring && state.routedVerified) ||
                        (state.secondMonitoring &&
                            state.secondRoutedVerified)
                    else -> state.monitoring && state.routedVerified
                }
                if (sourceReady) {
                    AudioEngine.setMonitorEnabled(true)
                } else {
                    AudioEngine.startMonitorForReturn()
                }
                updateNotification()
            }
            else -> {
                val compensation = intent?.getLongExtra(EXTRA_COMPENSATION_MS, 0L) ?: 0L
                val alreadyForeground = foregroundStarted
                ensureForeground(traceRecording = true)
                if (alreadyForeground) {
                    RecordingTrace.mark(
                        this,
                        "primeiro plano já estava de pé pelo retorno",
                    )
                }
                if (!AudioEngine.startRecording(compensation)) {
                    // Motor recusou depois do primeiro plano.
                    // Com retorno ligado o serviço continua
                    // para ele, sem retorno fecha limpo com o
                    // diagnóstico já na tela.
                    if (AudioEngine.state().monitorEnabled) {
                        returnStarted = true
                        registerListener()
                        updateNotification()
                    } else {
                        closeAfterForeground()
                    }
                    return
                }
                recordingStarted = true
                registerListener()
                RecordingTrace.mark(
                    this,
                    "ouvinte do serviço ligado depois do primeiro plano",
                )
                updateNotification()
            }
        }
    }

    private fun registerListener() {
        if (listenerRegistered) return
        listenerRegistered = true
        AudioEngine.addListener(this)
    }

    /** Sobe o primeiro plano uma única vez, logo na partida. */
    private fun ensureForeground(traceRecording: Boolean) {
        if (foregroundStarted) return
        startForegroundWithNotification()
        foregroundStarted = true
        if (traceRecording) {
            RecordingTrace.mark(this, "serviço em primeiro plano subiu")
        }
    }

    /**
     * Único caminho de encerramento do serviço. Se o primeiro
     * plano ainda não subiu, tenta subir antes de parar, para
     * nunca repetir o stopSelf antes do startForeground. Se
     * nem assim subir, o erro já foi registrado como
     * diagnóstico e o encerramento é o último recurso.
     */
    private fun closeAfterForeground() {
        if (!foregroundStarted) {
            try {
                ensureForeground(traceRecording = false)
            } catch (failure: Throwable) {
                Log.e(
                    "Sinal",
                    "Primeiro plano não subiu nem no fechamento",
                    failure,
                )
            }
        }
        stopForegroundQuietly()
        stopSelf()
    }

    override fun onDestroy() {
        if (listenerRegistered) {
            listenerRegistered = false
            try {
                AudioEngine.removeListener(this)
            } catch (_: Throwable) {
            }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onState(state: AudioEngine.State, structural: Boolean) {
        try {
            if (state.recording) recordingStarted = true
            if (state.monitorEnabled) returnStarted = true
            if (!structural) return
            // Fecha só quando gravação e retorno terminaram
            // de verdade, com o primeiro plano de pé. Estado
            // inicial é ignorado. Entrada desconectada com
            // retorno ligado mantém o serviço esperando a
            // reconexão, sem som até lá.
            val needed = state.recording || state.monitorEnabled
            if (foregroundStarted &&
                (recordingStarted || returnStarted) && !needed
            ) {
                closeAfterForeground()
            } else if (foregroundStarted) {
                updateNotification()
            }
        } catch (failure: Throwable) {
            Log.e("Sinal", "Falha ao encerrar serviço pela tela", failure)
        }
    }

    private fun stopForegroundQuietly() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
    }

    private fun notificationManager(): NotificationManager {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Gravação e retorno",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Aviso enquanto o Sinal grava ou " +
                    "mantém o retorno ligado"
            }
            manager.createNotificationChannel(channel)
        }
        return manager
    }

    private fun buildNotification(): Notification {
        val state = AudioEngine.state()
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = when {
            state.recording && state.recordingDual &&
                state.monitorEnabled ->
                "Sinal gravando duas faixas com retorno"
            state.recording && state.recordingDual ->
                "Sinal gravando duas faixas"
            state.recording && state.monitorEnabled ->
                "Sinal gravando com retorno"
            state.recording -> "Sinal gravando"
            state.monitorEnabled -> "Retorno do Sinal ligado"
            else -> "Sinal"
        }
        val guideNote = when {
            state.recording && state.guideCountingDown ->
                ". Faixa guia entra após a contagem"
            state.recording && state.guidePlaying ->
                ". Faixa guia tocando junto"
            else -> ""
        }
        val text = when {
            state.recording && state.recordingDual ->
                "Dois WAV secos separados da mesma sessão" +
                    if (state.silenceWarning.isNotBlank()) {
                        ". Atenção ao aviso de silêncio no app"
                    } else {
                        ""
                    } + guideNote
            state.recording && state.monitorEnabled ->
                "WAV seco e retorno ao vivo pela entrada escolhida" +
                    guideNote
            state.recording ->
                "WAV seco pela entrada escolhida" + guideNote
            state.monitorEnabled && state.selected == null &&
                state.monitorSource != 2 ->
                "Esperando a entrada voltar"
            state.monitorEnabled ->
                "Tocando em segundo plano até você desligar"
            else -> "Entrada USB"
        }
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_audio_online)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
        // Ações por broadcast, sem iniciar serviço em segundo
        // plano. Cada uma mexe só no seu lado.
        if (state.recording) {
            val stopIntent = PendingIntent.getBroadcast(
                this,
                1,
                Intent(this, StopRecordingReceiver::class.java).apply {
                    action = ACTION_STOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_pause,
                    "Parar gravação",
                    stopIntent,
                ).build(),
            )
        }
        if (state.monitorEnabled) {
            val stopReturnIntent = PendingIntent.getBroadcast(
                this,
                2,
                Intent(this, StopRecordingReceiver::class.java).apply {
                    action = ACTION_STOP_RETURN
                },
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_pause,
                    "Desligar retorno",
                    stopReturnIntent,
                ).build(),
            )
        }
        return builder.build()
    }

    private fun updateNotification() {
        if (!foregroundStarted) return
        try {
            notificationManager().notify(
                NOTIFICATION_ID,
                buildNotification(),
            )
        } catch (failure: Throwable) {
            Log.e("Sinal", "Falha ao atualizar notificação", failure)
        }
    }

    private fun startForegroundWithNotification() {
        notificationManager()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_START = "app.sinal.START_RECORDING"
        const val ACTION_STOP = "app.sinal.STOP_RECORDING"
        const val ACTION_START_RETURN = "app.sinal.START_RETURN"
        const val ACTION_STOP_RETURN = "app.sinal.STOP_RETURN"
        const val EXTRA_COMPENSATION_MS = "compensation_ms"
        private const val CHANNEL_ID = "gravacao"
        private const val NOTIFICATION_ID = 7

        /**
         * Pede o serviço em primeiro plano sem derrubar quem
         * chamou. Devolve false e registra diagnóstico quando o
         * Android recusa a partida na hora.
         */
        fun start(ctx: Context, compensationMs: Long): Boolean {
            RecordingTrace.install(ctx)
            return try {
                val intent = Intent(ctx, RecordingService::class.java).apply {
                    action = ACTION_START
                    putExtra(EXTRA_COMPENSATION_MS, compensationMs)
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    ctx.startForegroundService(intent)
                } else {
                    ctx.startService(intent)
                }
                RecordingTrace.mark(ctx, "serviço de gravação solicitado")
                true
            } catch (failure: Throwable) {
                AudioEngine.reportServiceFailure(
                    "solicitar serviço em primeiro plano",
                    failure,
                )
                false
            }
        }

        /**
         * Sobe o mesmo serviço para o retorno continuar em
         * segundo plano. Deve ser chamado com o app visível,
         * como manda a permissão de microfone em uso. Se o
         * serviço já estiver de pé gravando, só soma o retorno.
         */
        fun startReturn(ctx: Context): Boolean {
            RecordingTrace.install(ctx)
            return try {
                val intent = Intent(ctx, RecordingService::class.java).apply {
                    action = ACTION_START_RETURN
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    ctx.startForegroundService(intent)
                } else {
                    ctx.startService(intent)
                }
                true
            } catch (failure: Throwable) {
                AudioEngine.reportReturnServiceFailure(failure)
                false
            }
        }

        /**
         * Para a gravação pelo motor. O serviço só encerra se
         * o retorno também estiver desligado.
         */
        fun stop(ctx: Context) {
            try {
                AudioEngine.stopRecording()
            } catch (failure: Throwable) {
                Log.e("Sinal", "Falha ao parar gravação pela tela", failure)
            }
            if (!AudioEngine.state().monitorEnabled) {
                try {
                    ctx.stopService(
                        Intent(ctx, RecordingService::class.java),
                    )
                } catch (failure: Throwable) {
                    Log.e(
                        "Sinal",
                        "Falha ao encerrar serviço de gravação",
                        failure,
                    )
                }
            }
        }

        /** Desliga o retorno sem tocar na gravação. */
        fun stopReturn(ctx: Context) {
            try {
                AudioEngine.setMonitorEnabled(false)
            } catch (failure: Throwable) {
                Log.e("Sinal", "Falha ao desligar retorno", failure)
            }
            if (!AudioEngine.state().recording) {
                try {
                    ctx.stopService(
                        Intent(ctx, RecordingService::class.java),
                    )
                } catch (failure: Throwable) {
                    Log.e(
                        "Sinal",
                        "Falha ao encerrar serviço do retorno",
                        failure,
                    )
                }
            }
        }
    }
}

/** Ações da notificação, seguras em segundo plano. */
class StopRecordingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        try {
            RecordingTrace.install(context)
            AudioEngine.init(context)
            when (intent?.action) {
                RecordingService.ACTION_STOP_RETURN -> {
                    AudioEngine.setMonitorEnabled(false)
                    if (!AudioEngine.state().recording) {
                        context.stopService(
                            Intent(
                                context,
                                RecordingService::class.java,
                            ),
                        )
                    }
                }
                else -> {
                    AudioEngine.stopRecording()
                    if (!AudioEngine.state().monitorEnabled) {
                        context.stopService(
                            Intent(
                                context,
                                RecordingService::class.java,
                            ),
                        )
                    }
                }
            }
        } catch (failure: Throwable) {
            Log.e("Sinal", "Falha na ação da notificação", failure)
        }
    }
}
