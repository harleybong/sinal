package app.sinal

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue

/**
 * Captura seca de uma entrada escolhida pelo nome, com
 * segunda faixa opcional de outro aparelho ao mesmo tempo.
 *
 * A faixa 1 é o caminho provado na v0.1.4, entrada USB
 * detectada sozinha. A faixa 2, quando ligada, abre uma
 * segunda captura separada, outro USB no hub ou o microfone
 * interno, com medidor próprio e WAV próprio da mesma sessão.
 * As duas começam e param juntas e nunca são misturadas no
 * arquivo: mistura só existe na cópia ouvida no retorno,
 * quando a pessoa escolhe ouvir as duas. O mesmo aparelho nas
 * duas faixas é recusado na escolha.
 *
 * Caminho provado na documentação oficial do Android: enumerar
 * as entradas, fixar a escolhida com setPreferredDevice, usar a
 * fonte UNPROCESSED quando o aparelho declara suporte e
 * VOICE_RECOGNITION quando não declara, desligar ganho
 * automático, supressão de ruído e cancelamento de eco da
 * sessão, e conferir getRoutedDevice depois de iniciar, porque
 * a preferência não garante o aparelho real. Se o Android
 * rotear para outra entrada, a captura para e explica, nunca
 * grava o microfone errado em silêncio.
 *
 * O PCM de 16 bits em 44,1 kHz vai cru para o WAV. O núcleo
 * Rust só lê o bloco para o medidor e monta o cabeçalho.
 *
 * A faixa guia é só reprodução de um arquivo escolhido pelo
 * seletor de documento do Android, para tocar junto com a
 * gravação. Ela mora aqui no motor, e não na tela, para parar
 * junto com a gravação inclusive pela notificação e com a
 * tela apagada. Nenhum caminho mistura a guia no WAV: ela sai
 * pela mesma escolha de saída do retorno e nunca entra no
 * arquivo. A sincronia é de partida, sem trava de relógio
 * entre a reprodução e a captura.
 */
object AudioEngine {

    const val SAMPLE_RATE = 44100

    data class UsbInput(
        val key: String,
        val deviceId: Int,
        val name: String,
        val typeLabel: String,
        val sampleRates: List<Int>,
        val channelCounts: List<Int>,
        val detail: String,
        val type: Int = AudioDeviceInfo.TYPE_USB_DEVICE,
    ) {
        val isUsb: Boolean
            get() = type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        val isBuiltinMic: Boolean
            get() = type == AudioDeviceInfo.TYPE_BUILTIN_MIC
    }

    data class AudioOutput(
        val key: String,
        val deviceId: Int,
        val name: String,
        val type: Int,
        val typeLabel: String,
        val detail: String,
    )

    data class State(
        val devices: List<UsbInput> = emptyList(),
        val selectedKey: String = "",
        val selected: UsbInput? = null,
        val preparing: Boolean = false,
        val monitoring: Boolean = false,
        val routedVerified: Boolean = false,
        val routedName: String = "",
        val recording: Boolean = false,
        val calibrating: Boolean = false,
        val sourceLabel: String = "",
        val effectsLabel: String = "",
        val channels: Int = 0,
        val actualSampleRate: Int = 0,
        val peakDb: Double = -120.0,
        val rmsDb: Double = -120.0,
        val peakHoldDb: Double = -120.0,
        val clippingSamples: Int = 0,
        val elapsedMs: Long = 0L,
        val bytesWritten: Long = 0L,
        val error: String = "",
        val message: String = "",
        val lastRecordingPath: String = "",
        val calibrationMs: Double? = null,
        val calibrationMessage: String = "",
        val outputs: List<AudioOutput> = emptyList(),
        val selectedOutputKey: String = "",
        val selectedOutput: AudioOutput? = null,
        val monitorEnabled: Boolean = false,
        val monitorVolumePercent: Int = 25,
        val monitorActive: Boolean = false,
        val monitorRoutedName: String = "",
        val monitorError: String = "",
        val monitorDroppedFrames: Long = 0L,
        val monitorWrittenFrames: Long = 0L,
        val monitorPreferredName: String = "",
        val monitorMediaVolumePercent: Int = -1,
        val diagnosticError: String = "",
        val directRecording: Boolean = false,
        val serviceFailed: Boolean = false,
        val recordingIssue: String = "",
        // Segunda faixa separada, opcional. Espelha a faixa 1
        // para a tela mostrar medidor, fonte e roteamento
        // real de cada aparelho sem misturar os dois.
        val secondEnabled: Boolean = false,
        val secondSelectedKey: String = "",
        val secondSelected: UsbInput? = null,
        val secondPreparing: Boolean = false,
        val secondMonitoring: Boolean = false,
        val secondRoutedVerified: Boolean = false,
        val secondRoutedName: String = "",
        val secondSourceLabel: String = "",
        val secondEffectsLabel: String = "",
        val secondChannels: Int = 0,
        val secondActualSampleRate: Int = 0,
        val secondPeakDb: Double = -120.0,
        val secondRmsDb: Double = -120.0,
        val secondPeakHoldDb: Double = -120.0,
        val secondClippingSamples: Int = 0,
        val secondError: String = "",
        // Aviso honesto de captura silenciada pelo Android ou
        // de silêncio absoluto suspeito numa faixa enquanto a
        // outra tem sinal. Vazio quando está tudo confirmado.
        val silenceWarning: String = "",
        // Retorno: 1 ouve a faixa 1, 2 ouve a faixa 2, 3
        // ouve as duas misturadas só na cópia do retorno.
        val monitorSource: Int = 1,
        val recordingDual: Boolean = false,
        val lastRecordingPaths: List<String> = emptyList(),
        // Faixa guia: arquivo escolhido, armada para a próxima
        // gravação, posição e estado da reprodução. A guia é
        // só reprodução e nunca entra no WAV.
        val guideEnabled: Boolean = false,
        val guideName: String = "",
        val guideDurationMs: Long = 0L,
        val guidePositionMs: Long = 0L,
        val guidePlaying: Boolean = false,
        val guidePaused: Boolean = false,
        val guideFinished: Boolean = false,
        val guideCountingDown: Boolean = false,
        val guideCountdownRemainingMs: Long = 0L,
        val guideCountdownEnabled: Boolean = true,
        val guideRepeat: Boolean = false,
        val guideVolumePercent: Int = 70,
        val guideError: String = "",
        val guideOutputName: String = "",
        val guideReady: Boolean = false,
        // Marcadores da gravação atual, em ms desde o início.
        // Guardados fora do WAV, em arquivo lateral.
        val markersMs: List<Long> = emptyList(),
        // Trecho em repetição da guia e metrônomo. Só
        // reprodução, nunca entram no WAV gravado.
        val guideLoopEnabled: Boolean = false,
        val guideLoopStartMs: Long = -1L,
        val guideLoopEndMs: Long = -1L,
        val guideLoopRounds: Int = 0,
        val metronomeEnabled: Boolean = false,
        val metronomeSolo: Boolean = false,
        val metronomeBpm: Int = 100,
        val metronomeBeats: Int = 4,
        val metronomeBeatUnit: Int = 4,
        val metronomeVolumePercent: Int = 60,
        // Onda real: pico de cada bloco capturado, agregado
        // em colunas rolando. Só leitura para desenhar.
        val wave1: List<Float> = emptyList(),
        val wave2: List<Float> = emptyList(),
    )

    fun interface Listener {
        fun onState(state: State, structural: Boolean)
    }

    private val lock = Any()
    private val writerLock = Any()
    private val listeners = mutableSetOf<Listener>()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var appContext: Context? = null
    private var audioManager: AudioManager? = null
    private var deviceCallbackRegistered = false

    private var devices: List<UsbInput> = emptyList()
    private var deviceInfos: Map<String, AudioDeviceInfo> = emptyMap()
    private var selectedKey: String = ""
    // Escolha lembrada do Harley, separada da seleção ativa.
    // Uma única entrada conectada seleciona sozinha mesmo se
    // for outra, sem apagar a lembrada, que volta sozinha ao
    // reconectar. Com duas em hub, a seleção ativa só muda
    // pelo toque dele ou pela volta da lembrada.
    private var rememberedKey: String = ""
    private var selectedAuto = false
    // Segunda faixa: escolha lembrada própria, separada da
    // faixa 1, e nunca o mesmo aparelho nas duas.
    private var secondEnabled = false
    private var secondSelectedKey: String = ""
    private var secondRememberedKey: String = ""
    private var activeSecondKey: String = ""
    private var activeSecondDeviceId: Int = -1
    private var monitorSource = 1
    // A tela Gravar quer o monitor de pé. Sem entrada, o
    // desejo fica guardado e o callback de aparelhos, a
    // volta ao app ou a reconexão acordam o monitor sozinhos,
    // sem toque em Atualizar lista e sem polling.
    private var monitorDesired = false
    private var activeInputKey: String = ""
    private var activeDeviceId: Int = -1
    private var outputs: List<AudioOutput> = emptyList()
    private var outputInfos: Map<String, AudioDeviceInfo> = emptyMap()
    private var selectedOutputKey: String = ""
    private var monitorEnabled = false
    private var monitorVolumePercent = 25
    private var monitorActive = false
    private var monitorRoutedName = ""
    private var monitorError = ""
    private var monitorDroppedFrames = 0L
    private var monitorWrittenFrames = 0L
    private var monitorPreferredName = ""
    private var monitorPreferredKey = ""
    private var monitorMediaVolumePercent = -1
    private var monitorTrack: AudioTrack? = null
    private var monitorQueue: ArrayBlockingQueue<ByteArray>? = null
    // Filas de pareamento do retorno das duas faixas. Cada
    // captura entrega blocos do seu ritmo e a mistura só
    // acontece com um bloco de cada, sem segurar os WAV.
    private val returnFirstQueue = ArrayBlockingQueue<ByteArray>(4)
    private val returnSecondQueue = ArrayBlockingQueue<ByteArray>(4)
    private var returnFirstChannels = 0
    private var returnSecondChannels = 0
    private var monitorOutputChannels = 0
    private var monitorThread: Thread? = null
    private var monitorSessionId = 0

    // Faixa guia. O reprodutor só é mexido na thread
    // principal, para os avisos dele chegarem sempre no mesmo
    // lugar. A contagem opcional de 3 segundos roda com a
    // gravação já andando: o WAV começa na hora do toque e a
    // guia entra depois da contagem, com o atraso conhecido e
    // mostrado na tela. Sem contagem, a guia começa junto com
    // a gravação.
    private var guideUri: String = ""
    private var guideName: String = ""
    private var guideDurationMs = 0L
    private var guidePositionMs = 0L
    private var guideEnabled = false
    private var guideVolumePercent = 70
    private var guideRepeat = false
    private var guideCountdownEnabled = true
    private var guidePlaying = false
    private var guidePaused = false
    private var guideFinished = false
    private var guideError = ""
    private var guideOutputName = ""
    private var guidePermissionLost = false
    private var guidePermissionPersistent = true
    private var guidePlayer: MediaPlayer? = null
    private var guidePrepared = false
    private var guidePreparing = false
    private var guidePendingStart = false
    private var guidePendingFromStart = true
    private var guideCountdownEndsAt = 0L
    private var guideCountdownGeneration = 0
    private var guidePreferredOutputId = -1
    private var guideRoutedGraceUntil = 0L
    private var guideTickerRunning = false
    private var markersMs = mutableListOf<Long>()
    private var guideLoopEnabled = false
    private var guideLoopStartMs = -1L
    private var guideLoopEndMs = -1L
    private var guideLoopRounds = 0
    private var metronomeEnabled = false
    private var metronomeSolo = false
    private var metronomeBpm = 100
    private var metronomeBeats = 4
    private var metronomeBeatUnit = 4
    private var metronomeVolumePercent = 60
    private var metronomeThread: Thread? = null
    private var metronomeGeneration = 0
    // O2: ouvinte em primeiro plano. Sem ele, o estado dinâmico
    // não é copiado 20 vezes por segundo; gravação, notificação
    // e retorno seguem. O serviço registra como ouvinte sempre,
    // mas só pede estado dinâmico com a tela visível, marcado
    // pela Activity em setForegroundListener.
    @Volatile
    private var foregroundListener = false

    fun setForegroundListener(present: Boolean) {
        foregroundListener = present
        if (present) notifyListeners(structural = false)
    }

    private var sessionId = 0
    private var captureThread: Thread? = null
    private var recorder: AudioRecord? = null
    private var effects: List<AudioEffect> = emptyList()
    private var stopRequested = false
    private var preparing = false
    private var monitoring = false
    private var routedVerified = false
    private var routedName = ""
    private var sourceLabel = ""
    private var effectsLabel = ""
    private var channels = 0
    private var actualSampleRate = 0

    private var peakDb = -120.0
    private var rmsDb = -120.0
    private var peakHoldDb = -120.0
    private var peakHoldAt = 0L
    private var clippingSamples = 0
    private var lastNotifyAt = 0L

    private var secondSessionId = 0
    private var secondCaptureThread: Thread? = null
    private var secondRecorder: AudioRecord? = null
    private var secondEffects: List<AudioEffect> = emptyList()
    private var secondStopRequested = false
    private var secondPreparing = false
    private var secondMonitoring = false
    private var secondRoutedVerified = false
    private var secondRoutedName = ""
    private var secondSourceLabel = ""
    private var secondEffectsLabel = ""
    private var secondChannels = 0
    private var secondActualSampleRate = 0
    private var secondPeakDb = -120.0
    private var secondRmsDb = -120.0
    private var secondPeakHoldDb = -120.0
    private var secondPeakHoldAt = 0L
    private var secondClippingSamples = 0
    private var secondError = ""
    // Silêncio: relato direto do Android quando ele entrega,
    // mais relógio do último bloco com sinal em cada faixa
    // para o aviso de silêncio absoluto suspeito.
    private var firstSilencedByAndroid = false
    private var secondSilencedByAndroid = false
    private var firstLastSignalAt = 0L
    private var secondLastSignalAt = 0L
    private var silenceWarning = ""

    private val liveWave1 = ArrayDeque<Float>()
    private val liveWave2 = ArrayDeque<Float>()
    private var wavePending1 = 0f
    private var wavePending2 = 0f
    private var waveLastAt1 = 0L
    private var waveLastAt2 = 0L
    private val recordingPeaks1 = mutableListOf<Float>()
    private val recordingPeaks2 = mutableListOf<Float>()
    private var peakBucket1 = 0f
    private var peakBucket2 = 0f
    private var peakBucketAt1 = 0L
    private var peakBucketAt2 = 0L
    private var recordingCompensationMs = 0L

    private var writer: Writer? = null
    private var writer2: Writer? = null
    private var recording = false
    private var recordingDual = false
    private var lastRecordingPaths: List<String> = emptyList()
    private var recordStartedAt = 0L
    private var elapsedMs = 0L
    private var bytesWritten = 0L
    private var lastRecordingPath = ""

    private var calibrating = false
    private var calibrationEndsAt = 0L
    private var calibrationSamples = mutableListOf<Double>()
    private var lastCalibrationSampleAt = 0L
    private var calibrationMessage = ""

    private var error = ""
    private var message = ""
    private var diagnosticError = ""
    private var directRecording = false
    private var serviceFailed = false
    private var recordingIssue = ""

    private fun noteDiagnostic(stage: String, failure: Throwable) {
        val line = I18n.s(R.string.s001) + stage + ": " +
            failure.javaClass.simpleName + ": " +
            (failure.message ?: I18n.s(R.string.s002))
        synchronized(lock) { diagnosticError = line }
        Log.e("Riva", line, failure)
    }

    /**
     * Falha ao subir o serviço em primeiro plano. A gravação não
     * começou, nada foi gravado da entrada errada, e a tela
     * oferece o caminho direto com o app aberto.
     */
    fun reportServiceFailure(stage: String, failure: Throwable) {
        val line = I18n.s(R.string.s001) + stage + ": " +
            failure.javaClass.simpleName + ": " +
            (failure.message ?: I18n.s(R.string.s002))
        synchronized(lock) {
            diagnosticError = line
            recordingIssue = line
            serviceFailed = true
            error = I18n.s(R.string.s003) +
                I18n.s(R.string.s004)
        }
        Log.e("Riva", line, failure)
        appContext?.let { RecordingTrace.markFailed(it, stage, failure) }
        notifyListeners(structural = true)
    }

    /** Falha ao subir o serviço do retorno em segundo plano. */
    fun reportReturnServiceFailure(failure: Throwable) {
        val line = I18n.s(R.string.s005) +
            failure.javaClass.simpleName + ": " +
            (failure.message ?: I18n.s(R.string.s002))
        synchronized(lock) {
            diagnosticError = line
            monitorError = I18n.s(R.string.s006) +
                I18n.s(R.string.s007) +
                I18n.s(R.string.s008)
        }
        Log.e("Riva", line, failure)
        notifyListeners(structural = true)
    }

    private class Writer(
        val partial: File,
        val target: File,
        val stream: FileOutputStream,
        val channels: Int,
        var trimBytesRemaining: Long,
        var dataBytes: Long,
        var firstBlockTraced: Boolean = false,
    )

    fun init(ctx: Context) {
        RecordingTrace.install(ctx)
        try {
            synchronized(lock) {
                if (appContext != null) return
                appContext = ctx.applicationContext
                audioManager =
                    ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                rememberedKey = prefs().getString("entrada_usb", "") ?: ""
                selectedKey = rememberedKey
                secondRememberedKey =
                    prefs().getString("entrada_faixa2", "") ?: ""
                secondSelectedKey = secondRememberedKey
                secondEnabled = prefs().getBoolean("faixa2_ligada", false)
                monitorSource = prefs().getInt("retorno_fonte", 1)
                    .coerceIn(1, 3)
                if (!secondEnabled && monitorSource != 1) {
                    monitorSource = 1
                }
                selectedOutputKey = prefs().getString("saida_retorno", "") ?: ""
                monitorEnabled = prefs().getBoolean("retorno_ligado", false)
                monitorVolumePercent = prefs().getInt("retorno_volume", 25)
                    .coerceIn(0, 100)
                restoreGuideLocked(ctx)
            }
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s009), failure)
            return
        }
        try {
            registerDeviceCallback()
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s010), failure)
        }
        refreshDevices()
        // Prepara a guia restaurada na thread principal, sem
        // segurar a abertura. Se o arquivo sumiu, o erro
        // aparece no cartão Faixa guia e nada mais quebra.
        val shouldPrepare = synchronized(lock) {
            guideUri.isNotBlank() && !guidePermissionLost
        }
        if (shouldPrepare) {
            mainHandler.post {
                try {
                    prepareGuidePlayer()
                } catch (failure: Throwable) {
                    noteDiagnostic(I18n.s(R.string.s011), failure)
                }
            }
        }
    }

    /**
     * Restaura a faixa guia guardada. Só volta armada se a
     * permissão persistente de leitura ainda valer. Sem ela,
     * o nome continua visível e o cartão pede para escolher o
     * arquivo de novo, sem erro escondido.
     */
    private fun restoreGuideLocked(ctx: Context) {
        guideLoopEnabled = prefs().getBoolean("guia_trecho_ligado", false)
        guideLoopStartMs = prefs().getLong("guia_trecho_inicio", -1L)
        guideLoopEndMs = prefs().getLong("guia_trecho_fim", -1L)
        metronomeEnabled = prefs().getBoolean("metronomo_ligado", false)
        metronomeBpm = prefs().getInt("metronomo_bpm", 100).coerceIn(30, 240)
        metronomeBeats = prefs().getInt("metronomo_tempos", 4)
        metronomeBeatUnit = prefs().getInt("metronomo_unidade", 4)
        metronomeVolumePercent =
            prefs().getInt("metronomo_volume", 60).coerceIn(0, 100)
        guideUri = prefs().getString("guia_uri", "") ?: ""
        guideName = prefs().getString("guia_nome", "") ?: ""
        guideDurationMs = prefs().getLong("guia_duracao_ms", 0L)
        guideVolumePercent = prefs().getInt("guia_volume", 70)
            .coerceIn(0, 100)
        guideRepeat = prefs().getBoolean("guia_repetir", false)
        guideCountdownEnabled =
            prefs().getBoolean("guia_contagem", true)
        guideEnabled = prefs().getBoolean("guia_ligada", false)
        if (guideUri.isBlank()) {
            guideEnabled = false
            return
        }
        val uri = try {
            Uri.parse(guideUri)
        } catch (_: Throwable) {
            null
        }
        val stillAllowed = uri != null && try {
            ctx.contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isReadPermission
            }
        } catch (_: Throwable) {
            false
        }
        guidePermissionPersistent = stillAllowed
        if (!stillAllowed) {
            guidePermissionLost = true
            guideEnabled = false
            guideError = I18n.s(R.string.s012) +
                I18n.s(R.string.s013) +
                I18n.s(R.string.s014)
        }
    }

    private fun prefs() = appContext!!.getSharedPreferences("sinal", Context.MODE_PRIVATE)

    fun addListener(listener: Listener) {
        synchronized(lock) { listeners.add(listener) }
        try {
            listener.onState(snapshot(), true)
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s015), failure)
        }
    }

    fun removeListener(listener: Listener) {
        synchronized(lock) { listeners.remove(listener) }
    }

    fun state(): State = snapshot()

    private fun snapshot(): State = synchronized(lock) {
        State(
            devices = devices,
            selectedKey = selectedKey,
            selected = devices.firstOrNull { it.key == selectedKey },
            preparing = preparing,
            monitoring = monitoring,
            routedVerified = routedVerified,
            routedName = routedName,
            recording = recording,
            calibrating = calibrating,
            sourceLabel = sourceLabel,
            effectsLabel = effectsLabel,
            channels = channels,
            actualSampleRate = actualSampleRate,
            peakDb = peakDb,
            rmsDb = rmsDb,
            peakHoldDb = peakHoldDb,
            clippingSamples = clippingSamples,
            elapsedMs = if (recording) {
                SystemClock.elapsedRealtime() - recordStartedAt
            } else {
                elapsedMs
            },
            bytesWritten = bytesWritten,
            error = error,
            message = message,
            lastRecordingPath = lastRecordingPath,
            calibrationMs = calibrationFor(selectedKey),
            calibrationMessage = calibrationMessage,
            outputs = outputs,
            selectedOutputKey = selectedOutputKey,
            selectedOutput = outputs.firstOrNull { it.key == selectedOutputKey },
            monitorEnabled = monitorEnabled,
            monitorVolumePercent = monitorVolumePercent,
            monitorActive = monitorActive,
            monitorRoutedName = monitorRoutedName,
            monitorError = monitorError,
            monitorDroppedFrames = monitorDroppedFrames,
            monitorWrittenFrames = monitorWrittenFrames,
            monitorPreferredName = monitorPreferredName,
            monitorMediaVolumePercent = monitorMediaVolumePercent,
            diagnosticError = diagnosticError,
            directRecording = directRecording,
            serviceFailed = serviceFailed,
            recordingIssue = recordingIssue,
            secondEnabled = secondEnabled,
            secondSelectedKey = secondSelectedKey,
            secondSelected = devices.firstOrNull {
                it.key == secondSelectedKey
            },
            secondPreparing = secondPreparing,
            secondMonitoring = secondMonitoring,
            secondRoutedVerified = secondRoutedVerified,
            secondRoutedName = secondRoutedName,
            secondSourceLabel = secondSourceLabel,
            secondEffectsLabel = secondEffectsLabel,
            secondChannels = secondChannels,
            secondActualSampleRate = secondActualSampleRate,
            secondPeakDb = secondPeakDb,
            secondRmsDb = secondRmsDb,
            secondPeakHoldDb = secondPeakHoldDb,
            secondClippingSamples = secondClippingSamples,
            secondError = secondError,
            silenceWarning = silenceWarning,
            monitorSource = monitorSource,
            recordingDual = recordingDual,
            lastRecordingPaths = lastRecordingPaths,
            guideEnabled = guideEnabled,
            guideName = guideName,
            guideDurationMs = guideDurationMs,
            guidePositionMs = guidePositionMs,
            guidePlaying = guidePlaying,
            guidePaused = guidePaused,
            guideFinished = guideFinished,
            guideCountingDown = guideCountdownEndsAt > 0L,
            guideCountdownRemainingMs = if (guideCountdownEndsAt > 0L) {
                (guideCountdownEndsAt -
                    SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            } else {
                0L
            },
            guideCountdownEnabled = guideCountdownEnabled,
            guideRepeat = guideRepeat,
            guideVolumePercent = guideVolumePercent,
            guideError = if (guideError.isNotBlank()) {
                guideError
            } else if (!guidePermissionPersistent &&
                guideUri.isNotBlank()
            ) {
                I18n.s(R.string.s016) +
                    I18n.s(R.string.s017) +
                    I18n.s(R.string.s018) +
                    I18n.s(R.string.s019)
            } else {
                ""
            },
            guideOutputName = guideOutputName,
            guideReady = guideUri.isNotBlank() && !guidePermissionLost,
            markersMs = markersMs.toList(),
            guideLoopEnabled = guideLoopEnabled,
            guideLoopStartMs = guideLoopStartMs,
            guideLoopEndMs = guideLoopEndMs,
            guideLoopRounds = guideLoopRounds,
            metronomeEnabled = metronomeEnabled,
            metronomeSolo = metronomeSolo,
            metronomeBpm = metronomeBpm,
            metronomeBeats = metronomeBeats,
            metronomeBeatUnit = metronomeBeatUnit,
            metronomeVolumePercent = metronomeVolumePercent,
            wave1 = liveWave1.toList(),
            wave2 = liveWave2.toList(),
        )
    }

    private fun notifyListeners(structural: Boolean) {
        // O2: sem tela em primeiro plano, o tique dinâmico de
        // 20 por segundo não copia o State inteiro. Mudança
        // estrutural continua chegando ao serviço, que mantém
        // notificação e gravação com a tela apagada.
        if (!structural && !foregroundListener) return
        val targets = synchronized(lock) { listeners.toList() }
        if (targets.isEmpty()) return
        val state = snapshot()
        mainHandler.post {
            for (listener in targets) {
                try {
                    listener.onState(state, structural)
                } catch (failure: Throwable) {
                    noteDiagnostic(I18n.s(R.string.s020), failure)
                }
            }
        }
    }

    private fun registerDeviceCallback() {
        val manager = audioManager ?: return
        synchronized(lock) {
            if (deviceCallbackRegistered) return
            deviceCallbackRegistered = true
        }
        try {
            manager.registerAudioDeviceCallback(
                object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                    // Documentação oficial: AudioDeviceCallback
                    // avisa conexão e desconexão de aparelhos de
                    // áudio. Ligar o cabo com o app aberto entra
                    // aqui, seleciona sozinho e acorda o monitor.
                    refreshDevices()
                    maybeRestartAutomaticReturn()
                    maybeRerouteAutomaticGuide()
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                    val removedSelected = synchronized(lock) {
                        removedDevices.any { info ->
                            devices.firstOrNull { it.key == selectedKey }?.deviceId == info.id
                        }
                    }
                    val removedSecond = synchronized(lock) {
                        secondEnabled && removedDevices.any { info ->
                            devices.firstOrNull {
                                it.key == secondSelectedKey
                            }?.deviceId == info.id
                        }
                    }
                    if ((removedSelected || removedSecond) &&
                        snapshot().recording
                    ) {
                        stopRecording(
                            if (removedSecond && !removedSelected) {
                                I18n.s(R.string.s021) +
                                    I18n.s(R.string.s022) +
                                    I18n.s(R.string.s023)
                            } else {
                                I18n.s(R.string.s024) +
                                    I18n.s(R.string.s025)
                            },
                        )
                        if (removedSelected) stopCapture()
                        if (removedSecond) stopSecondCapture()
                    } else {
                        if (removedSelected && snapshot().monitoring) {
                            synchronized(lock) {
                                error = I18n.s(R.string.s026)
                            }
                            stopCapture()
                        }
                        if (removedSecond && snapshot().secondMonitoring) {
                            synchronized(lock) {
                                secondError =
                                    I18n.s(R.string.s027)
                            }
                            stopSecondCapture()
                        }
                    }
                    val removedOutput = synchronized(lock) {
                        selectedOutputKey.isNotBlank() &&
                            removedDevices.any { info ->
                                outputs.firstOrNull {
                                    it.key == selectedOutputKey
                                }?.deviceId == info.id
                            }
                    }
                    if (removedOutput && snapshot().monitorEnabled) {
                        stopMonitorTrack(
                            I18n.s(R.string.s028) +
                                I18n.s(R.string.s029),
                            disable = true,
                        )
                    }
                    val removedGuideOutput = synchronized(lock) {
                        guidePlaying && guidePreferredOutputId >= 0 &&
                            removedDevices.any {
                                it.id == guidePreferredOutputId
                            }
                    }
                    if (removedGuideOutput) {
                        // A guia para com aviso, a gravação
                        // continua intacta.
                        stopGuidePlayback(
                            I18n.s(R.string.s030) +
                                I18n.s(R.string.s031),
                        )
                    }
                    refreshDevices()
                    maybeRestartAutomaticReturn()
                    maybeRerouteAutomaticGuide()
                }
                },
                mainHandler,
            )
        } catch (failure: Throwable) {
            synchronized(lock) { deviceCallbackRegistered = false }
            noteDiagnostic(I18n.s(R.string.s010), failure)
        }
    }

    private fun typeLabel(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_USB_DEVICE -> I18n.s(R.string.s032)
        AudioDeviceInfo.TYPE_USB_HEADSET -> I18n.s(R.string.s033)
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> I18n.s(R.string.s034)
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> I18n.s(R.string.s035)
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> I18n.s(R.string.s036)
        else -> I18n.s(R.string.s037)
    }

    private fun isUsefulInput(type: Int): Boolean = type in setOf(
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY,
        AudioDeviceInfo.TYPE_BUILTIN_MIC,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
    )

    private fun outputTypeLabel(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> I18n.s(R.string.s038)
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> I18n.s(R.string.s036)
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> I18n.s(R.string.s039)
        AudioDeviceInfo.TYPE_USB_DEVICE -> I18n.s(R.string.s032)
        AudioDeviceInfo.TYPE_USB_HEADSET -> I18n.s(R.string.s033)
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> I18n.s(R.string.s034)
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> I18n.s(R.string.s040)
        AudioDeviceInfo.TYPE_HDMI,
        AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI_EARC -> "HDMI"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> I18n.s(R.string.s041)
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> I18n.s(R.string.s042)
        AudioDeviceInfo.TYPE_DOCK,
        AudioDeviceInfo.TYPE_DOCK_ANALOG -> I18n.s(R.string.s043)
        else -> I18n.s(R.string.s044)
    }

    private fun isUsefulOutput(type: Int): Boolean = type in setOf(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_HDMI,
        AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI_EARC,
        AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL,
        AudioDeviceInfo.TYPE_DOCK,
        AudioDeviceInfo.TYPE_DOCK_ANALOG,
    ) || (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET) ||
        (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_SPEAKER)

    /** Volume de mídia do aparelho, só leitura para diagnóstico. */
    private fun readMediaVolumePercent(): Int {
        val manager = audioManager ?: return -1
        return try {
            val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max <= 0) {
                -1
            } else {
                manager.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
            }
        } catch (_: Throwable) {
            -1
        }
    }

    /**
     * Saída do retorno no modo Automático. Nunca cai na saída
     * USB de um aparelho como o Tank-G, onde o som some para
     * quem espera o alto-falante do celular. Fone com fio e
     * Bluetooth vêm primeiro, sem fone o padrão é o
     * alto-falante interno. USB só entra se for fone USB ou se
     * a pessoa escolher aquela saída pelo nome.
     */
    private fun automaticOutput(): AudioOutput? {
        val priority = listOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
        )
        val current = synchronized(lock) { outputs }
        for (type in priority) {
            current.firstOrNull { it.type == type }?.let { return it }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            current.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }?.let { return it }
            current.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
            }?.let { return it }
        }
        return null
    }

    private fun keyFor(info: AudioDeviceInfo): String {
        val address = if (Build.VERSION.SDK_INT >= 28) info.address else ""
        return listOf(
            info.productName?.toString()?.trim().orEmpty(),
            info.type.toString(),
            address.orEmpty(),
        ).joinToString("|")
    }

    /**
     * Padrão da faixa 2 ao ligar: microfone interno quando a
     * faixa 1 é USB, senão a primeira entrada diferente da
     * faixa 1. Nunca o mesmo aparelho nas duas faixas.
     */
    private fun defaultSecondKey(
        available: List<UsbInput>,
        firstKey: String,
    ): String {
        val first = available.firstOrNull { it.key == firstKey }
        val candidates = available.filter { it.key != firstKey }
        if (first != null && first.isUsb) {
            candidates.firstOrNull { it.isBuiltinMic }?.let {
                return it.key
            }
        }
        return candidates.firstOrNull { it.isUsb }?.key
            ?: candidates.firstOrNull()?.key
            ?: ""
    }

    /** Devolve true se a lista de aparelhos mudou. A volta ao
     * app usa isso para não redesenhar quando nada mudou. */
    fun refreshDevices(): Boolean {
        return try {
            refreshDevicesInternal()
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s045), failure)
            notifyListeners(structural = true)
            true
        }
    }

    private fun refreshDevicesInternal(): Boolean {
        val manager = audioManager ?: run {
            synchronized(lock) {
                diagnosticError = I18n.s(R.string.s046) +
                    I18n.s(R.string.s047)
            }
            return false
        }
        // Entradas pelo nome: USB primeiro, como sempre, mais
        // o microfone interno e o microfone do fone com fio,
        // para a segunda faixa poder ser USB mais celular.
        var builtinSeen = false
        val inputs = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { isUsefulInput(it.type) }
            .filter { info ->
                // O S25+ declara duas entradas internas que
                // apontam para o mesmo microfone físico de
                // baixo. Listar uma vez só, sem inventar
                // frontal e traseiro.
                if (info.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                    if (builtinSeen) false else {
                        builtinSeen = true
                        true
                    }
                } else {
                    true
                }
            }
            .sortedWith(
                compareBy<AudioDeviceInfo> {
                    when {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC -> 2
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET -> 1
                        else -> 0
                    }
                }.thenBy { it.id },
            )
        // Dois aparelhos iguais no hub podem chegar com o
        // mesmo nome, tipo e endereço. Nesse caso a chave e o
        // nome ganham um número para as duas faixas poderem
        // escolher aparelhos diferentes de verdade.
        val keyCounts = inputs.groupingBy { keyFor(it) }.eachCount()
        val keySeen = mutableMapOf<String, Int>()
        val mappedPairs = inputs.map { info ->
            val baseKey = keyFor(info)
            val ordinal = (keySeen[baseKey] ?: 0) + 1
            keySeen[baseKey] = ordinal
            val duplicate = (keyCounts[baseKey] ?: 0) > 1
            val key = if (duplicate) baseKey + "|id" + info.id else baseKey
            val product = info.productName?.toString()?.trim()
                ?.takeIf { it.isNotBlank() }
            val plainName = when {
                info.type == AudioDeviceInfo.TYPE_BUILTIN_MIC ->
                    I18n.s(R.string.riva_phone_mic)
                product != null -> product
                info.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ->
                    I18n.s(R.string.s049)
                else -> I18n.s(R.string.s050)
            }
            val name = if (duplicate) {
                plainName + " (" + ordinal + ")"
            } else {
                plainName
            }
            val rates = info.sampleRates.toList()
            val counts = info.channelCounts.toList()
            // Linha curta da lista limpa: tipo e canais que a
            // captura usa. Taxas ficam no diagnóstico.
            val chosenChannels = when {
                counts.contains(2) -> 2
                counts.contains(1) -> 1
                counts.isNotEmpty() -> counts.max().coerceIn(1, 2)
                else -> 0
            }
            val shortType = when {
                info.type == AudioDeviceInfo.TYPE_BUILTIN_MIC ->
                    I18n.s(R.string.riva_builtin)
                info.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ->
                    typeLabel(info.type)
                else -> I18n.s(R.string.riva_usb)
            }
            val parts = mutableListOf(shortType)
            if (chosenChannels > 0) {
                parts.add(
                    if (chosenChannels == 1) {
                        I18n.s(R.string.s052)
                    } else {
                        I18n.s(R.string.s053, chosenChannels)
                    },
                )
            }
            UsbInput(
                key = key,
                deviceId = info.id,
                name = name,
                typeLabel = typeLabel(info.type),
                sampleRates = rates,
                channelCounts = counts,
                detail = parts.joinToString(" · "),
                type = info.type,
            ) to info
        }
        val mapped = mappedPairs.map { it.first }
        val outputDevices = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { isUsefulOutput(it.type) }
        val mappedOutputs = outputDevices.map { info ->
            val label = outputTypeLabel(info.type)
            val product = info.productName?.toString()?.trim()
                ?.takeIf { it.isNotBlank() }
            val name = when {
                info.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> I18n.s(R.string.s038)
                product != null -> product
                else -> label
            }
            AudioOutput(
                key = keyFor(info),
                deviceId = info.id,
                name = name,
                type = info.type,
                typeLabel = label,
                detail = if (name == label) label else label + " · " + name,
            )
        }.distinctBy { it.key }
        var changed = false
        var selectionChanged = false
        var activeDeviceGone = false
        var activeSecondDeviceGone = false
        synchronized(lock) {
            monitorMediaVolumePercent = readMediaVolumePercent()
            val hadSelectedPresent = devices.any { it.key == selectedKey }
            changed = mapped != devices || mappedOutputs != outputs
            devices = mapped
            deviceInfos = mappedPairs.associate { it.first.key to it.second }
            outputs = mappedOutputs
            outputInfos = outputDevices.associateBy { keyFor(it) }
            val presentKeys = mapped.map { it.key }.toSet()
            val usbMapped = mapped.filter { it.isUsb }
            val previousSelected = selectedKey
            // Detecção automática da faixa 1 continua sendo a
            // da v0.1.4: uma única entrada USB conectada
            // seleciona sozinha, mesmo com o microfone interno
            // sempre presente na lista. O microfone interno só
            // entra na faixa 1 pelo toque dele.
            selectedKey = when {
                rememberedKey in presentKeys &&
                    (selectedKey !in presentKeys || selectedAuto) &&
                    !(secondEnabled && rememberedKey == secondSelectedKey) ->
                    rememberedKey
                selectedKey in presentKeys &&
                    !(secondEnabled && selectedKey == secondSelectedKey) ->
                    selectedKey
                usbMapped.size == 1 &&
                    !(secondEnabled &&
                        usbMapped.first().key == secondSelectedKey) ->
                    usbMapped.first().key
                else -> ""
            }
            // Segunda faixa: escolha lembrada volta sozinha ao
            // reconectar. Aparelho da faixa 2 que sumiu fica
            // esperando com a chave guardada, sem trocar de
            // aparelho em silêncio. Padrão só quando ainda não
            // há escolha ou ela colide com a faixa 1.
            if (secondEnabled) {
                val previousSecond = secondSelectedKey
                secondSelectedKey = when {
                    secondSelectedKey in presentKeys &&
                        secondSelectedKey != selectedKey ->
                        secondSelectedKey
                    secondRememberedKey in presentKeys &&
                        secondRememberedKey != selectedKey ->
                        secondRememberedKey
                    secondSelectedKey.isNotBlank() &&
                        secondSelectedKey != selectedKey ->
                        secondSelectedKey
                    else -> defaultSecondKey(mapped, selectedKey)
                }
                if (secondSelectedKey != previousSecond) {
                    changed = true
                    selectionChanged = true
                }
                if (secondSelectedKey.isNotBlank() &&
                    secondSelectedKey in presentKeys &&
                    secondRememberedKey != secondSelectedKey
                ) {
                    secondRememberedKey = secondSelectedKey
                    prefs().edit()
                        .putString("entrada_faixa2", secondRememberedKey)
                        .apply()
                }
                if (secondSelectedKey in presentKeys &&
                    secondError.startsWith(I18n.s(R.string.s054))
                ) {
                    secondError = ""
                }
            }
            selectedAuto = selectedKey.isNotBlank() &&
                selectedKey != rememberedKey
            if (rememberedKey.isBlank() && selectedKey.isNotBlank()) {
                rememberedKey = selectedKey
                prefs().edit().putString("entrada_usb", rememberedKey).apply()
            }
            selectionChanged = selectedKey != previousSelected
            if (selectionChanged) changed = true
            if (selectedKey.isBlank()) {
                routedVerified = false
                routedName = ""
                peakDb = -120.0
                rmsDb = -120.0
                if (hadSelectedPresent && !recording) {
                    error = I18n.s(R.string.s024) +
                        I18n.s(R.string.s055)
                }
            } else if (error.startsWith(I18n.s(R.string.s056)) ||
                error.startsWith(I18n.s(R.string.s057)) ||
                error.startsWith(I18n.s(R.string.s058))
            ) {
                error = ""
            }
            val active = mapped.firstOrNull { it.key == selectedKey }
            activeDeviceGone = (monitoring || preparing) &&
                (active == null || active.key != activeInputKey ||
                    active.deviceId != activeDeviceId)
            val activeSecond = mapped.firstOrNull {
                it.key == secondSelectedKey
            }
            activeSecondDeviceGone = secondEnabled &&
                (secondMonitoring || secondPreparing) &&
                (activeSecond == null ||
                    activeSecond.key != activeSecondKey ||
                    activeSecond.deviceId != activeSecondDeviceId)
        }
        if (activeSecondDeviceGone) {
            stopSecondCapture()
        }
        if (activeDeviceGone) {
            // A captura atual é de um aparelho que sumiu ou foi
            // trocado. Para a sessão velha, o fechamento dela
            // retoma o monitor na entrada nova se a tela ainda
            // quiser monitor.
            stopCapture()
        }
        if (changed) notifyListeners(structural = true)
        if (changed || selectionChanged) maybeStartDesiredMonitor()
        return changed || selectionChanged
    }

    /**
     * Acorda o monitor quando a tela Gravar quer monitor e uma
     * entrada acabou de aparecer, voltar ou ser selecionada
     * sozinha. Só roda em mudança de aparelho, volta ao app ou
     * toque manual, nunca em polling.
     */
    private fun maybeStartDesiredMonitor() {
        val shouldStart = synchronized(lock) {
            (monitorDesired || monitorEnabled) && !recording &&
                !monitoring && !preparing &&
                devices.any { it.key == selectedKey }
        }
        val shouldStartSecond = synchronized(lock) {
            secondEnabled && (monitorDesired || monitorEnabled) &&
                !recording && !secondMonitoring && !secondPreparing &&
                secondSelectedKey.isNotBlank() &&
                secondSelectedKey != selectedKey &&
                devices.any { it.key == secondSelectedKey }
        }
        if (shouldStart) {
            try {
                startMonitorInternal()
            } catch (failure: Throwable) {
                noteDiagnostic(I18n.s(R.string.s059), failure)
                notifyListeners(structural = true)
            }
        }
        if (shouldStartSecond) {
            try {
                startSecondMonitorInternal()
            } catch (failure: Throwable) {
                noteDiagnostic(I18n.s(R.string.s060), failure)
                notifyListeners(structural = true)
            }
        }
    }

    /**
     * No Automático, ligar ou tirar fone muda a saída sensata.
     * O retorno reinicia na saída nova em vez de ficar preso
     * numa saída que sumiu ou que deixou de ser a esperada.
     */
    private fun maybeRestartAutomaticReturn() {
        val shouldRestart = synchronized(lock) {
            monitorEnabled && monitorActive &&
                selectedOutputKey.isBlank() &&
                automaticOutput()?.key != monitorPreferredKey
        }
        if (!shouldRestart) return
        val currentChannels = desiredReturnChannels()
        stopMonitorTrack("", disable = false)
        if (currentChannels > 0) startMonitorTrack(currentChannels)
    }

    fun select(key: String) {
        try {
            selectInternal(key)
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s061), failure)
            notifyListeners(structural = true)
        }
    }

    private fun selectInternal(key: String) {
        var wasMonitoring = false
        var desired = false
        var refused = false
        synchronized(lock) {
            if (recording) return
            if (secondEnabled && key == secondSelectedKey &&
                key.isNotBlank()
            ) {
                // Mesmo aparelho nas duas faixas gravaria a
                // mesma fonte duas vezes fingindo ser duas.
                error = I18n.s(R.string.s062) +
                    I18n.s(R.string.s063)
                refused = true
                return@synchronized
            }
            // Toque dele vira a escolha lembrada, mesmo se a
            // entrada já estava selecionada sozinha.
            rememberedKey = key
            selectedAuto = false
            prefs().edit().putString("entrada_usb", key).apply()
            if (key == selectedKey) return@synchronized
            selectedKey = key
            error = ""
            message = ""
            calibrationMessage = ""
            wasMonitoring = monitoring || preparing
            desired = monitorDesired || monitorEnabled
        }
        notifyListeners(structural = true)
        if (refused) return
        if (wasMonitoring) {
            stopCapture()
            startMonitor()
        } else if (desired) {
            maybeStartDesiredMonitor()
        }
    }

    /** Liga ou desliga a segunda faixa separada. */
    fun setSecondEnabled(enabled: Boolean) {
        try {
            setSecondEnabledInternal(enabled)
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s064), failure)
            notifyListeners(structural = true)
        }
    }

    private fun setSecondEnabledInternal(enabled: Boolean) {
        synchronized(lock) {
            if (recording) {
                secondError = I18n.s(R.string.s065)
                notifyListeners(structural = true)
                return
            }
            secondEnabled = enabled
            secondError = ""
            prefs().edit().putBoolean("faixa2_ligada", enabled).apply()
            if (!enabled) {
                secondSilencedByAndroid = false
                if (monitorSource != 1) {
                    monitorSource = 1
                    prefs().edit().putInt("retorno_fonte", 1).apply()
                }
            }
        }
        if (enabled) {
            refreshDevices()
            synchronized(lock) {
                if (secondSelectedKey.isBlank() ||
                    secondSelectedKey == selectedKey
                ) {
                    secondSelectedKey =
                        defaultSecondKey(devices, selectedKey)
                    if (secondSelectedKey.isNotBlank()) {
                        secondRememberedKey = secondSelectedKey
                        prefs().edit()
                            .putString("entrada_faixa2", secondRememberedKey)
                            .apply()
                    }
                }
                if (secondSelectedKey.isBlank()) {
                    secondError = I18n.s(R.string.s066) +
                        I18n.s(R.string.s067) +
                        I18n.s(R.string.s068)
                }
            }
            maybeStartDesiredMonitor()
        } else {
            stopSecondCapture()
            updateSilenceWarning()
            restartReturnTrackIfNeeded()
        }
        notifyListeners(structural = true)
    }

    /** Escolha do aparelho da faixa 2 pelo nome. */
    fun selectSecond(key: String) {
        try {
            selectSecondInternal(key)
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s069), failure)
            notifyListeners(structural = true)
        }
    }

    private fun selectSecondInternal(key: String) {
        var wasMonitoring = false
        var desired = false
        var refused = false
        synchronized(lock) {
            if (recording) return
            if (key.isNotBlank() && key == selectedKey) {
                secondError = I18n.s(R.string.s070) +
                    I18n.s(R.string.s071)
                refused = true
                return@synchronized
            }
            secondRememberedKey = key
            prefs().edit().putString("entrada_faixa2", key).apply()
            if (key == secondSelectedKey) return@synchronized
            secondSelectedKey = key
            secondError = ""
            wasMonitoring = secondMonitoring || secondPreparing
            desired = monitorDesired || monitorEnabled
        }
        notifyListeners(structural = true)
        if (refused) return
        if (wasMonitoring) {
            stopSecondCapture()
            if (desired) {
                // O fechamento da captura velha retoma na nova
                // pelo caminho de reconexão, e este chamado
                // cobre o caso de ela já ter fechado.
                mainHandler.postDelayed(
                    { maybeStartDesiredMonitor() },
                    200L,
                )
            }
        } else if (desired) {
            maybeStartDesiredMonitor()
        }
    }

    /**
     * Fonte ouvida no retorno: 1 faixa 1, 2 faixa 2, 3 as
     * duas misturadas só na cópia ouvida. Nenhum WAV muda.
     */
    fun setMonitorSource(source: Int) {
        try {
            val wanted = source.coerceIn(1, 3)
            synchronized(lock) {
                if (wanted > 1 && !secondEnabled) {
                    monitorError = I18n.s(R.string.s072) +
                        I18n.s(R.string.s073)
                    notifyListeners(structural = true)
                    return
                }
                if (wanted == monitorSource) return
                monitorSource = wanted
                monitorError = ""
                prefs().edit().putInt("retorno_fonte", wanted).apply()
            }
            returnFirstQueue.clear()
            returnSecondQueue.clear()
            restartReturnTrackIfNeeded()
            maybeStartDesiredMonitor()
            notifyListeners(structural = true)
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s074), failure)
            notifyListeners(structural = true)
        }
    }

    /** Reinicia a saída do retorno se o formato ouvido mudou. */
    private fun restartReturnTrackIfNeeded() {
        val active = synchronized(lock) { monitorActive }
        if (!active) {
            maybeStartMonitorTrackIfReady()
            return
        }
        val wanted = desiredReturnChannels()
        val current = synchronized(lock) { monitorOutputChannels }
        if (wanted > 0 && wanted != current) {
            stopMonitorTrack("", disable = false)
            startMonitorTrack(wanted)
        }
    }


    fun setMonitorEnabled(enabled: Boolean) {
        try {
            setMonitorEnabledInternal(enabled)
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s075), failure)
            notifyListeners(structural = true)
        }
    }

    private fun setMonitorEnabledInternal(enabled: Boolean) {
        synchronized(lock) {
            monitorEnabled = enabled
            monitorError = ""
            prefs().edit().putBoolean("retorno_ligado", enabled).apply()
        }
        if (enabled) {
            refreshDevices()
            maybeStartDesiredMonitor()
            maybeStartMonitorTrackIfReady()
        } else {
            stopMonitorTrack("", disable = false)
            // Sem tela querendo monitor e sem gravação, as
            // capturas fecham junto com o retorno.
            val idle = synchronized(lock) {
                !monitorDesired && !recording
            }
            if (idle) {
                stopCapture()
                stopSecondCapture()
            }
        }
        notifyListeners(structural = true)
    }

    fun setMonitorVolume(percent: Int) {
        try {
            setMonitorVolumeInternal(percent)
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s076), failure)
            notifyListeners(structural = true)
        }
    }

    private fun setMonitorVolumeInternal(percent: Int) {
        synchronized(lock) {
            monitorVolumePercent = percent.coerceIn(0, 100)
            prefs().edit()
                .putInt("retorno_volume", monitorVolumePercent)
                .apply()
        }
    }

    fun selectOutput(key: String) {
        try {
            selectOutputInternal(key)
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s077), failure)
            notifyListeners(structural = true)
        }
    }

    private fun selectOutputInternal(key: String) {
        val restart: Boolean
        val currentChannels: Int
        synchronized(lock) {
            if (key == selectedOutputKey) return
            selectedOutputKey = key
            monitorError = ""
            prefs().edit().putString("saida_retorno", key).apply()
            restart = monitorEnabled && monitorActive
            currentChannels = desiredReturnChannels()
        }
        if (restart && currentChannels > 0) {
            stopMonitorTrack("", disable = false)
            startMonitorTrack(currentChannels)
        }
        // A guia usa a mesma escolha de saída do retorno.
        // Trocar a saída com a guia tocando redireciona a
        // guia junto, sem parar a gravação.
        if (synchronized(lock) { guidePlaying }) {
            applyGuideOutput()
        }
        notifyListeners(structural = true)
    }

    // Faixa guia: só reprodução, nunca mistura no WAV. A
    // saída é a mesma escolha do cartão Retorno, inclusive o
    // Automático que nunca cai na saída USB do pedal, mas a
    // guia toca mesmo com o retorno desligado.

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    /** Arma ou desarma a guia para a próxima gravação. */

    /** Marca o instante atual da gravação sem parar. O marcador
     * vai para arquivo lateral junto do WAV, nunca dentro dele,
     * e é gravado na hora para sobreviver a fechar o app. */
    fun addMarker() {
        val targets: List<File>
        val atMs: Long
        synchronized(lock) {
            if (!recording) return
            atMs = (SystemClock.elapsedRealtime() - recordStartedAt)
                .coerceAtLeast(0L)
            if (markersMs.lastOrNull()?.let { atMs - it < 250L } == true) {
                return
            }
            markersMs.add(atMs)
            targets = listOfNotNull(writer?.target, writer2?.target)
        }
        val copy = synchronized(lock) { markersMs.toList() }
        for (target in targets) {
            try {
                RecordingStore.writeMarkers(target, copy)
            } catch (_: Throwable) {
            }
        }
        notifyListeners(structural = true)
    }

    fun setGuideLoopEnabled(enabled: Boolean) {
        synchronized(lock) {
            guideLoopEnabled = enabled
            if (enabled) guideLoopRounds = 0
            prefs().edit().putBoolean("guia_trecho_ligado", enabled).apply()
        }
        notifyListeners(structural = true)
    }

    /** Marca início ou fim do trecho na posição atual da guia. */
    fun markGuideLoopPoint(start: Boolean) {
        synchronized(lock) {
            val position = if (guidePlaying && guidePrepared) {
                try {
                    guidePlayer?.currentPosition?.toLong() ?: guidePositionMs
                } catch (_: Throwable) {
                    guidePositionMs
                }
            } else {
                guidePositionMs
            }
            if (start) {
                guideLoopStartMs = position.coerceAtLeast(0L)
                if (guideLoopEndMs in 0..guideLoopStartMs) {
                    guideLoopEndMs = -1L
                }
            } else {
                guideLoopEndMs = position.coerceAtLeast(0L)
                if (guideLoopStartMs >= guideLoopEndMs) {
                    guideLoopStartMs = 0L
                }
            }
            guideLoopRounds = 0
            prefs().edit()
                .putLong("guia_trecho_inicio", guideLoopStartMs)
                .putLong("guia_trecho_fim", guideLoopEndMs)
                .apply()
        }
        notifyListeners(structural = true)
    }

    fun clearGuideLoop() {
        synchronized(lock) {
            guideLoopEnabled = false
            guideLoopStartMs = -1L
            guideLoopEndMs = -1L
            guideLoopRounds = 0
            prefs().edit()
                .putBoolean("guia_trecho_ligado", false)
                .putLong("guia_trecho_inicio", -1L)
                .putLong("guia_trecho_fim", -1L)
                .apply()
        }
        notifyListeners(structural = true)
    }

    fun setMetronomeEnabled(enabled: Boolean) {
        synchronized(lock) {
            metronomeEnabled = enabled
            if (!enabled) metronomeSolo = false
            prefs().edit().putBoolean("metronomo_ligado", enabled).apply()
        }
        updateMetronome()
        notifyListeners(structural = true)
    }

    fun setMetronomeSolo(solo: Boolean) {
        synchronized(lock) {
            metronomeSolo = solo
            if (solo) metronomeEnabled = true
        }
        updateMetronome()
        notifyListeners(structural = true)
    }

    fun setMetronomeBpm(bpm: Int) {
        synchronized(lock) {
            metronomeBpm = bpm.coerceIn(30, 240)
            prefs().edit().putInt("metronomo_bpm", metronomeBpm).apply()
        }
        updateMetronome()
        notifyListeners(structural = false)
    }

    fun setMetronomeSignature(beats: Int, unit: Int) {
        synchronized(lock) {
            metronomeBeats = beats.coerceIn(1, 12)
            metronomeBeatUnit = unit.coerceIn(2, 16)
            prefs().edit()
                .putInt("metronomo_tempos", metronomeBeats)
                .putInt("metronomo_unidade", metronomeBeatUnit)
                .apply()
        }
        updateMetronome()
        notifyListeners(structural = true)
    }

    fun setMetronomeVolume(percent: Int) {
        synchronized(lock) {
            metronomeVolumePercent = percent.coerceIn(0, 100)
            prefs().edit()
                .putInt("metronomo_volume", metronomeVolumePercent)
                .apply()
        }
        notifyListeners(structural = false)
    }

    /** Liga ou desliga a thread do clique conforme o estado:
     * metrônomo armado toca junto com a guia, ou sozinho no
     * modo solo. É só reprodução, fora do WAV, como a guia. */
    private fun updateMetronome() {
        val shouldRun = synchronized(lock) {
            metronomeEnabled && (metronomeSolo || guidePlaying)
        }
        synchronized(lock) {
            metronomeGeneration += 1
            if (!shouldRun) {
                metronomeThread?.interrupt()
                metronomeThread = null
                return
            }
            val generation = metronomeGeneration
            metronomeThread?.interrupt()
            metronomeThread = Thread({
                metronomeLoop(generation)
            }, "riva-metronomo").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun metronomeLoop(generation: Int) {
        var track: AudioTrack? = null
        try {
            val minBuffer = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(4096)
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(minBuffer)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.play()
            var beat = 0
            var nextAt = SystemClock.elapsedRealtime()
            while (synchronized(lock) {
                    generation == metronomeGeneration && metronomeEnabled &&
                        (metronomeSolo || guidePlaying)
                }
            ) {
                val bpm: Int
                val beats: Int
                val unit: Int
                val volume: Int
                synchronized(lock) {
                    bpm = metronomeBpm
                    beats = metronomeBeats
                    unit = metronomeBeatUnit
                    volume = metronomeVolumePercent
                }
                // BPM conta semínimas. Em 6/8 o clique é a colcheia,
                // metade do tempo da semínima.
                val intervalMs = if (unit == 8) {
                    30000L / bpm.coerceAtLeast(1)
                } else {
                    60000L / bpm.coerceAtLeast(1)
                }
                val accent = beat % beats.coerceAtLeast(1) == 0
                val click = clickSamples(accent, volume)
                track.write(click, 0, click.size)
                beat += 1
                nextAt += intervalMs
                val sleep = nextAt - SystemClock.elapsedRealtime()
                if (sleep > 0L) {
                    Thread.sleep(sleep)
                } else {
                    nextAt = SystemClock.elapsedRealtime()
                }
            }
        } catch (_: InterruptedException) {
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s011), failure)
        } finally {
            try {
                track?.stop()
            } catch (_: Throwable) {
            }
            try {
                track?.release()
            } catch (_: Throwable) {
            }
        }
    }

    /** Clique gerado: seno curto com decaimento, acento mais
     * agudo e forte no primeiro tempo. Sem arquivo. */
    private fun updateMetronomeLockedLater() {
        mainHandler.post { updateMetronome() }
    }

    private fun clickSamples(accent: Boolean, volumePercent: Int): ShortArray {
        val frames = SAMPLE_RATE * 45 / 1000
        val frequency = if (accent) 1760.0 else 1175.0
        val peak = (volumePercent.coerceIn(0, 100) / 100.0) *
            (if (accent) 0.9 else 0.6) * 32767.0
        return ShortArray(frames) { index ->
            val decay = 1.0 - index.toDouble() / frames
            (kotlin.math.sin(
                2.0 * Math.PI * frequency * index / SAMPLE_RATE,
            ) * peak * decay * decay).toInt().toShort()
        }
    }

    fun setGuideEnabled(enabled: Boolean) {
        try {
            synchronized(lock) {
                if (enabled &&
                    (guideUri.isBlank() || guidePermissionLost)
                ) {
                    if (guideError.isBlank()) {
                        guideError = I18n.s(R.string.s078) +
                            I18n.s(R.string.s079)
                    }
                    notifyListeners(structural = true)
                    return
                }
                guideEnabled = enabled
                prefs().edit().putBoolean("guia_ligada", enabled)
                    .apply()
            }
            if (enabled) {
                runOnMain {
                    if (!guidePrepared && !guidePreparing) {
                        prepareGuidePlayer()
                    }
                }
            }
            notifyListeners(structural = true)
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s080), failure)
            notifyListeners(structural = true)
        }
    }

    fun setGuideVolume(percent: Int) {
        try {
            val volume = percent.coerceIn(0, 100)
            synchronized(lock) {
                guideVolumePercent = volume
                prefs().edit().putInt("guia_volume", volume).apply()
            }
            runOnMain {
                try {
                    val level = volume / 100f
                    guidePlayer?.setVolume(level, level)
                } catch (_: Throwable) {
                }
            }
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s081), failure)
        }
    }

    fun setGuideRepeat(repeat: Boolean) {
        try {
            synchronized(lock) {
                guideRepeat = repeat
                prefs().edit().putBoolean("guia_repetir", repeat)
                    .apply()
            }
            runOnMain {
                try {
                    guidePlayer?.isLooping = repeat
                } catch (_: Throwable) {
                }
            }
            notifyListeners(structural = true)
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s082), failure)
            notifyListeners(structural = true)
        }
    }

    fun setGuideCountdown(enabled: Boolean) {
        try {
            synchronized(lock) {
                guideCountdownEnabled = enabled
                prefs().edit().putBoolean("guia_contagem", enabled)
                    .apply()
            }
            notifyListeners(structural = true)
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s083), failure)
            notifyListeners(structural = true)
        }
    }

    /**
     * Arquivo vindo do seletor de documento do Android. Sem
     * permissão ampla de armazenamento: só a permissão de
     * leitura daquele arquivo, persistente quando o Android
     * der. Nome e duração são lidos fora da thread principal.
     */
    fun chooseGuideDocument(uri: Uri) {
        val ctx = appContext ?: return
        Thread({
            var persistent = false
            try {
                ctx.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                persistent = true
            } catch (_: Throwable) {
                persistent = false
            }
            var name = ""
            try {
                ctx.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(
                            OpenableColumns.DISPLAY_NAME,
                        )
                        if (index >= 0) {
                            name = cursor.getString(index) ?: ""
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            if (name.isBlank()) {
                name = uri.lastPathSegment
                    ?.substringAfterLast('/')
                    ?.takeIf { it.isNotBlank() }
                    ?: I18n.s(R.string.s084)
            }
            var duration = 0L
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(ctx, uri)
                duration = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION,
                )?.toLongOrNull() ?: 0L
            } catch (_: Throwable) {
                duration = 0L
            } finally {
                try {
                    retriever.release()
                } catch (_: Throwable) {
                }
            }
            mainHandler.post {
                try {
                    installGuideDocument(uri, name, duration, persistent)
                } catch (failure: Throwable) {
                    noteDiagnostic(I18n.s(R.string.s085), failure)
                    notifyListeners(structural = true)
                }
            }
        }, "sinal-guia").start()
    }

    private fun installGuideDocument(
        uri: Uri,
        name: String,
        durationMs: Long,
        persistent: Boolean,
    ) {
        val ctx = appContext ?: return
        if (synchronized(lock) { recording }) {
            synchronized(lock) {
                guideError = I18n.s(R.string.s086) +
                    I18n.s(R.string.s087)
            }
            notifyListeners(structural = true)
            return
        }
        val oldUri = synchronized(lock) { guideUri }
        if (oldUri.isNotBlank() && oldUri != uri.toString()) {
            try {
                ctx.contentResolver.releasePersistableUriPermission(
                    Uri.parse(oldUri),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (_: Throwable) {
            }
        }
        releaseGuidePlayer()
        synchronized(lock) {
            guideCountdownGeneration += 1
            guideCountdownEndsAt = 0L
            guideUri = uri.toString()
            guideName = name
            guideDurationMs = durationMs.coerceAtLeast(0L)
            guidePositionMs = 0L
            guidePlaying = false
            guidePaused = false
            guideFinished = false
            guideError = ""
            guideOutputName = ""
            guidePermissionLost = false
            guidePermissionPersistent = persistent
            // Escolher o arquivo já arma a guia para a
            // próxima gravação. O interruptor desarma.
            guideEnabled = true
            prefs().edit()
                .putString("guia_uri", guideUri)
                .putString("guia_nome", guideName)
                .putLong("guia_duracao_ms", guideDurationMs)
                .putBoolean("guia_ligada", true)
                .apply()
        }
        prepareGuidePlayer()
        notifyListeners(structural = true)
    }

    /** Remove a guia escolhida e devolve a permissão dela. */
    fun clearGuide() {
        try {
            runOnMain {
                val ctx = appContext ?: return@runOnMain
                if (synchronized(lock) { recording }) {
                    synchronized(lock) {
                        guideError = I18n.s(R.string.s088) +
                            I18n.s(R.string.s089)
                    }
                    notifyListeners(structural = true)
                    return@runOnMain
                }
                val oldUri = synchronized(lock) { guideUri }
                releaseGuidePlayer()
                if (oldUri.isNotBlank()) {
                    try {
                        ctx.contentResolver
                            .releasePersistableUriPermission(
                                Uri.parse(oldUri),
                                Intent.FLAG_GRANT_READ_URI_PERMISSION,
                            )
                    } catch (_: Throwable) {
                    }
                }
                synchronized(lock) {
                    guideCountdownGeneration += 1
                    guideCountdownEndsAt = 0L
                    guideUri = ""
                    guideName = ""
                    guideDurationMs = 0L
                    guidePositionMs = 0L
                    guideEnabled = false
                    guidePlaying = false
                    guidePaused = false
                    guideFinished = false
                    guideError = ""
                    guideOutputName = ""
                    guidePermissionLost = false
                    guidePermissionPersistent = true
                    prefs().edit()
                        .remove("guia_uri")
                        .remove("guia_nome")
                        .remove("guia_duracao_ms")
                        .putBoolean("guia_ligada", false)
                        .apply()
                }
                notifyListeners(structural = true)
            }
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s090), failure)
            notifyListeners(structural = true)
        }
    }

    /**
     * Botão de ouvir da guia: ouve antes de gravar, pausa e
     * continua durante a gravação e, na contagem, começa a
     * guia na hora. Pausar durante a gravação quebra o
     * alinhamento de partida, e a tela avisa isso.
     */
    fun toggleGuidePlayback() {
        try {
            runOnMain {
                val counting = synchronized(lock) {
                    guideCountdownEndsAt > 0L
                }
                val playing = synchronized(lock) { guidePlaying }
                val paused = synchronized(lock) { guidePaused }
                when {
                    counting -> {
                        synchronized(lock) {
                            guideCountdownGeneration += 1
                            guideCountdownEndsAt = 0L
                        }
                        startGuidePlayback(fromStart = true)
                    }
                    playing -> pauseGuidePlayback()
                    paused -> startGuidePlayback(fromStart = false)
                    else -> startGuidePlayback(fromStart = true)
                }
            }
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s091), failure)
            notifyListeners(structural = true)
        }
    }

    /** Prévia da guia não segue em segundo plano. */
    fun pauseGuidePreview() {
        runOnMain {
            val shouldPause = synchronized(lock) {
                guidePlaying && !recording
            }
            if (shouldPause) pauseGuidePlayback()
        }
    }

    private fun releaseGuidePlayer() {
        val player = guidePlayer
        guidePlayer = null
        guidePrepared = false
        guidePreparing = false
        guidePendingStart = false
        try {
            player?.stop()
        } catch (_: Throwable) {
        }
        try {
            player?.release()
        } catch (_: Throwable) {
        }
    }

    /**
     * Prepara o reprodutor da guia na thread principal, sem
     * bloquear a tela: arquivo em nuvem ou cartão lento não
     * segura a abertura nem o toque em Gravar. Se a gravação
     * começar antes de preparar, a guia entra assim que
     * preparar e o cartão mostra o estado.
     */
    private fun prepareGuidePlayer() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { prepareGuidePlayer() }
            return
        }
        val ctx = appContext ?: return
        val uriText = synchronized(lock) { guideUri }
        if (uriText.isBlank() ||
            synchronized(lock) { guidePermissionLost }
        ) {
            return
        }
        releaseGuidePlayer()
        guidePreparing = true
        try {
            val player = MediaPlayer()
            guidePlayer = player
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            player.setOnPreparedListener { prepared ->
                guidePreparing = false
                guidePrepared = true
                try {
                    val duration = prepared.duration.toLong()
                    if (duration > 0L) {
                        synchronized(lock) {
                            guideDurationMs = duration
                            prefs().edit()
                                .putLong("guia_duracao_ms", duration)
                                .apply()
                        }
                    }
                    val level = synchronized(lock) {
                        guideVolumePercent
                    } / 100f
                    prepared.setVolume(level, level)
                    prepared.isLooping =
                        synchronized(lock) { guideRepeat }
                } catch (_: Throwable) {
                }
                if (guidePendingStart) {
                    guidePendingStart = false
                    startGuidePlayback(guidePendingFromStart)
                } else {
                    notifyListeners(structural = true)
                }
            }
            player.setOnCompletionListener {
                // Sem repetir, a guia termina e a gravação
                // continua até a pessoa parar.
                synchronized(lock) {
                    guidePlaying = false
                    guidePaused = false
                    guideFinished = true
                    if (guideDurationMs > 0L) {
                        guidePositionMs = guideDurationMs
                    }
                }
                updateMetronome()
                notifyListeners(structural = true)
            }
            player.setOnErrorListener { _, what, extra ->
                guidePreparing = false
                guidePrepared = false
                guidePendingStart = false
                synchronized(lock) {
                    guidePlaying = false
                    guidePaused = false
                    guideError = I18n.s(R.string.s092) +
                        I18n.s(R.string.s093, what, extra) +
                        I18n.s(R.string.s094) +
                        I18n.s(R.string.s095)
                }
                notifyListeners(structural = true)
                true
            }
            player.setDataSource(ctx, Uri.parse(uriText))
            player.prepareAsync()
        } catch (failure: Throwable) {
            guidePreparing = false
            guidePrepared = false
            guidePendingStart = false
            releaseGuidePlayer()
            synchronized(lock) {
                guidePlaying = false
                guidePaused = false
                guideError = I18n.s(R.string.s096) +
                    (failure.message ?: I18n.s(R.string.s097)) +
                    I18n.s(R.string.s098) +
                    I18n.s(R.string.s095)
            }
            Log.e("Riva", I18n.s(R.string.s099), failure)
            notifyListeners(structural = true)
        }
    }

    /**
     * Fixa a guia na mesma saída escolhida para o retorno.
     * No Automático vale a mesma regra do retorno: fone
     * quando houver, senão alto-falante, nunca a saída USB
     * do pedal. Devolve false com erro legível quando não há
     * saída, sem tocar na gravação.
     */
    private fun applyGuideOutput(): Boolean {
        val player = guidePlayer ?: return false
        val chosen: AudioOutput?
        val info: AudioDeviceInfo?
        synchronized(lock) {
            chosen = if (selectedOutputKey.isBlank()) {
                automaticOutput()
            } else {
                outputs.firstOrNull { it.key == selectedOutputKey }
            }
            info = chosen?.let { outputInfos[it.key] }
        }
        if (chosen == null || info == null) {
            synchronized(lock) {
                guideError = if (selectedOutputKey.isBlank()) {
                    I18n.s(R.string.s100) +
                        I18n.s(R.string.s101) +
                        I18n.s(R.string.s102) +
                        I18n.s(R.string.s103)
                } else {
                    I18n.s(R.string.s104) +
                        I18n.s(R.string.s105) +
                        I18n.s(R.string.s106) +
                        I18n.s(R.string.s103)
                }
            }
            notifyListeners(structural = true)
            return false
        }
        if (Build.VERSION.SDK_INT >= 28) {
            val accepted = try {
                player.setPreferredDevice(info)
            } catch (_: Throwable) {
                false
            }
            if (!accepted) {
                synchronized(lock) {
                    guideError = I18n.s(R.string.s107) +
                        I18n.s(R.string.s108) + chosen.name + I18n.s(R.string.s109) +
                        I18n.s(R.string.s110) +
                        I18n.s(R.string.s103)
                }
                notifyListeners(structural = true)
                return false
            }
        }
        synchronized(lock) {
            guidePreferredOutputId = info.id
            guideOutputName = chosen.name + " (" + chosen.typeLabel + ")"
            // Folga para o roteamento real assentar antes de
            // conferir. Divergência depois da folga para a
            // guia com aviso, como no retorno.
            guideRoutedGraceUntil =
                SystemClock.elapsedRealtime() + 1500L
        }
        return true
    }

    /** No Automático, fone ligado ou tirado redireciona a guia. */
    private fun maybeRerouteAutomaticGuide() {
        runOnMain {
            val shouldReroute = synchronized(lock) {
                guidePlaying && selectedOutputKey.isBlank() &&
                    automaticOutput()?.deviceId !=
                    guidePreferredOutputId
            }
            if (shouldReroute) applyGuideOutput()
        }
    }

    private fun startGuidePlayback(fromStart: Boolean): Boolean {
        val ready = synchronized(lock) {
            guideUri.isNotBlank() && !guidePermissionLost
        }
        if (!ready) {
            synchronized(lock) {
                if (guideError.isBlank()) {
                    guideError = I18n.s(R.string.s078) +
                        I18n.s(R.string.s111)
                }
            }
            notifyListeners(structural = true)
            return false
        }
        if (!guidePrepared) {
            guidePendingStart = true
            guidePendingFromStart = fromStart
            if (!guidePreparing) prepareGuidePlayer()
            notifyListeners(structural = true)
            return true
        }
        if (!applyGuideOutput()) {
            synchronized(lock) {
                guidePlaying = false
                guidePaused = false
            }
            return false
        }
        val player = guidePlayer ?: return false
        return try {
            val level = synchronized(lock) { guideVolumePercent } / 100f
            player.setVolume(level, level)
            player.isLooping = synchronized(lock) { guideRepeat }
            if (fromStart) {
                player.seekTo(0)
                synchronized(lock) { guidePositionMs = 0L }
            }
            player.start()
            synchronized(lock) {
                guidePlaying = true
                guidePaused = false
                guideFinished = false
                guideError = ""
            }
            updateMetronome()
            scheduleGuideTicker()
            notifyListeners(structural = true)
            true
        } catch (failure: Throwable) {
            synchronized(lock) {
                guidePlaying = false
                guidePaused = false
                guideError = I18n.s(R.string.s112) +
                    (failure.message ?: I18n.s(R.string.s097)) +
                    I18n.s(R.string.s113)
            }
            Log.e("Riva", I18n.s(R.string.s114), failure)
            notifyListeners(structural = true)
            false
        }
    }

    private fun pauseGuidePlayback() {
        try {
            guidePlayer?.let { player ->
                if (guidePrepared) {
                    synchronized(lock) {
                        guidePositionMs = player.currentPosition
                            .toLong().coerceAtLeast(0L)
                    }
                }
                player.pause()
            }
        } catch (_: Throwable) {
        }
        synchronized(lock) {
            guidePlaying = false
            guidePaused = true
            guideFinished = false
            updateMetronomeLockedLater()
        }
        notifyListeners(structural = true)
    }

    /**
     * Para a guia e volta para o começo. Erro anterior fica
     * visível quando a mensagem vem vazia, para a pessoa ver
     * por que a guia não tocou naquela gravação.
     */
    private fun stopGuidePlayback(message: String) {
        runOnMain {
            synchronized(lock) {
                guideCountdownGeneration += 1
                guideCountdownEndsAt = 0L
            }
            guidePendingStart = false
            try {
                guidePlayer?.pause()
            } catch (_: Throwable) {
            }
            try {
                if (guidePrepared) guidePlayer?.seekTo(0)
            } catch (_: Throwable) {
            }
            synchronized(lock) {
                guidePlaying = false
                guidePaused = false
                guideFinished = false
                guidePositionMs = 0L
                if (message.isNotBlank()) guideError = message
            }
            updateMetronome()
            notifyListeners(structural = true)
        }
    }

    /**
     * Começo da gravação com guia armada. Com contagem, a
     * gravação já está rodando e a guia entra 3 segundos
     * depois, atraso conhecido e mostrado na tela. Sem
     * contagem, a guia começa junto. Falha da guia nunca
     * para nem atrasa a gravação.
     */
    private fun startGuideForRecording() {
        val armed = synchronized(lock) {
            guideEnabled && guideUri.isNotBlank() &&
                !guidePermissionLost
        }
        if (!armed) return
        runOnMain {
            if (!synchronized(lock) { recording }) return@runOnMain
            synchronized(lock) {
                guideCountdownGeneration += 1
                guideCountdownEndsAt = 0L
                guidePlaying = false
                guidePaused = false
                guideFinished = false
                guidePositionMs = 0L
                guideError = ""
            }
            guidePendingStart = false
            try {
                guidePlayer?.pause()
            } catch (_: Throwable) {
            }
            val countdown = synchronized(lock) {
                guideCountdownEnabled
            }
            if (!countdown) {
                startGuidePlayback(fromStart = true)
                return@runOnMain
            }
            val generation = synchronized(lock) {
                guideCountdownGeneration += 1
                guideCountdownEndsAt =
                    SystemClock.elapsedRealtime() + 3000L
                guideCountdownGeneration
            }
            // Prepara durante a contagem para a entrada ser
            // imediata no fim dela.
            if (guidePrepared) {
                try {
                    guidePlayer?.seekTo(0)
                } catch (_: Throwable) {
                }
            } else if (!guidePreparing) {
                prepareGuidePlayer()
            }
            scheduleGuideTicker()
            notifyListeners(structural = true)
            mainHandler.postDelayed(
                {
                    val stillCounting = synchronized(lock) {
                        generation == guideCountdownGeneration &&
                            guideCountdownEndsAt > 0L && recording
                    }
                    if (stillCounting) {
                        synchronized(lock) {
                            guideCountdownEndsAt = 0L
                        }
                        startGuidePlayback(fromStart = true)
                    }
                },
                3000L,
            )
        }
    }

    /** Parar a gravação para a guia junto, sempre. */
    private fun stopGuideForRecording() {
        stopGuidePlayback("")
    }

    private val guideTicker = object : Runnable {
        override fun run() {
            var keepGoing = false
            try {
                val now = SystemClock.elapsedRealtime()
                val playing = synchronized(lock) { guidePlaying }
                val counting = synchronized(lock) {
                    guideCountdownEndsAt > 0L
                }
                if (playing && guidePrepared) {
                    try {
                        var position = guidePlayer
                            ?.currentPosition?.toLong() ?: 0L
                        // Trecho em repetição: ao passar do fim,
                        // volta ao início e conta a volta. Só
                        // reprodução, fora do WAV.
                        val loopSeek = synchronized(lock) {
                            if (guideLoopEnabled &&
                                guideLoopStartMs >= 0L &&
                                guideLoopEndMs > guideLoopStartMs &&
                                position >= guideLoopEndMs
                            ) {
                                guideLoopRounds += 1
                                guideLoopStartMs
                            } else {
                                -1L
                            }
                        }
                        if (loopSeek >= 0L) {
                            guidePlayer?.seekTo(loopSeek.toInt())
                            position = loopSeek
                        }
                        synchronized(lock) {
                            guidePositionMs = position.coerceAtLeast(0L)
                            if (guideDurationMs > 0L) {
                                guidePositionMs = guidePositionMs
                                    .coerceAtMost(guideDurationMs)
                            }
                        }
                    } catch (_: Throwable) {
                    }
                    // Roteamento real conferido como no
                    // retorno: saída errada para a guia com
                    // aviso e a gravação continua intacta.
                    if (Build.VERSION.SDK_INT >= 28 &&
                        now >= synchronized(lock) {
                            guideRoutedGraceUntil
                        }
                    ) {
                        val routed = try {
                            guidePlayer?.routedDevice
                        } catch (_: Throwable) {
                            null
                        }
                        val preferred = synchronized(lock) {
                            guidePreferredOutputId
                        }
                        if (routed != null && preferred >= 0 &&
                            routed.id != preferred
                        ) {
                            val routedLabel = routed.productName
                                ?.toString()?.trim()
                                ?.takeIf { it.isNotBlank() }
                                ?: outputTypeLabel(routed.type)
                            val expected = synchronized(lock) {
                                guideOutputName
                            }
                            stopGuidePlayback(
                                I18n.s(R.string.s115) +
                                    I18n.s(R.string.s116) + routedLabel +
                                    I18n.s(R.string.s117) + expected +
                                    I18n.s(R.string.s118) +
                                    I18n.s(R.string.s119),
                            )
                            synchronized(lock) {
                                guideTickerRunning = false
                            }
                            return
                        }
                    }
                }
                keepGoing = playing || counting
                if (keepGoing) {
                    notifyListeners(structural = false)
                }
            } catch (failure: Throwable) {
                noteDiagnostic(I18n.s(R.string.s120), failure)
            }
            if (keepGoing) {
                val loopOn = synchronized(lock) { guideLoopEnabled }
                mainHandler.postDelayed(this, if (loopOn) 50L else 250L)
            } else {
                synchronized(lock) { guideTickerRunning = false }
            }
        }
    }

    private fun scheduleGuideTicker() {
        val shouldStart = synchronized(lock) {
            if (guideTickerRunning) {
                false
            } else {
                guideTickerRunning = true
                true
            }
        }
        if (shouldStart) mainHandler.post(guideTicker)
    }

    /**
     * Canais da saída do retorno conforme a fonte ouvida.
     * Faixa sozinha mantém os canais dela, como na v0.1.4.
     * As duas juntas saem em estéreo misturado só no retorno.
     */
    private fun desiredReturnChannels(): Int = synchronized(lock) {
        when (monitorSource) {
            2 -> secondChannels
            3 -> if (routedVerified || secondRoutedVerified) 2 else 0
            else -> channels
        }
    }

    /** Abre a saída do retorno quando a fonte ouvida confirmou. */
    private fun maybeStartMonitorTrackIfReady() {
        val ready = synchronized(lock) {
            monitorEnabled && !monitorActive && when (monitorSource) {
                2 -> secondMonitoring && secondRoutedVerified
                3 -> (monitoring && routedVerified) ||
                    (secondMonitoring && secondRoutedVerified)
                else -> monitoring && routedVerified
            }
        }
        if (!ready) return
        val wanted = desiredReturnChannels()
        if (wanted > 0) startMonitorTrack(wanted)
    }

    private fun startMonitorTrack(captureChannels: Int) {
        // Lista fresca antes de escolher: fone ligado ou tirado
        // muda a saída sensata do Automático.
        refreshDevices()
        val outputInfo: AudioDeviceInfo?
        val outputLabel: String
        synchronized(lock) {
            if (!monitorEnabled || monitorActive || captureChannels <= 0) return
            monitorMediaVolumePercent = readMediaVolumePercent()
            val chosen = if (selectedOutputKey.isBlank()) {
                automaticOutput()
            } else {
                outputs.firstOrNull { it.key == selectedOutputKey }
            }
            if (chosen == null) {
                monitorError = if (selectedOutputKey.isBlank()) {
                    I18n.s(R.string.s121) +
                        I18n.s(R.string.s122)
                } else {
                    I18n.s(R.string.s123) +
                        I18n.s(R.string.s124)
                }
                monitorEnabled = false
                prefs().edit().putBoolean("retorno_ligado", false).apply()
                notifyListeners(structural = true)
                return
            }
            outputInfo = outputInfos[chosen.key]
            if (outputInfo == null) {
                monitorError = I18n.s(R.string.s125) +
                    chosen.name + I18n.s(R.string.s126) +
                    I18n.s(R.string.s127)
                monitorEnabled = false
                prefs().edit().putBoolean("retorno_ligado", false).apply()
                notifyListeners(structural = true)
                return
            }
            outputLabel = chosen.name + " (" + chosen.typeLabel + ")"
            monitorPreferredName = outputLabel
            monitorPreferredKey = chosen.key
            monitorWrittenFrames = 0L
            monitorDroppedFrames = 0L
            monitorSessionId += 1
        }
        val monitorId = synchronized(lock) { monitorSessionId }
        try {
            val channelMask = if (captureChannels == 2) {
                AudioFormat.CHANNEL_OUT_STEREO
            } else {
                AudioFormat.CHANNEL_OUT_MONO
            }
            val minBuffer = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuffer <= 0) {
                throw IOException(I18n.s(R.string.s128))
            }
            val format = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(channelMask)
                .build()
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val builder = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuffer * 2, 8192))
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (Build.VERSION.SDK_INT >= 26) {
                builder.setPerformanceMode(
                    AudioTrack.PERFORMANCE_MODE_LOW_LATENCY,
                )
            }
            val track = builder.build()
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                throw IOException(I18n.s(R.string.s129))
            }
            // setPreferredDevice é preferência, não garantia. O
            // roteamento real é conferido com getRoutedDevice
            // depois do play, e divergência vira erro visível.
            if (!track.setPreferredDevice(outputInfo)) {
                track.release()
                throw IOException(
                    I18n.s(R.string.s130) + outputLabel,
                )
            }
            track.setVolume(1.0f)
            val queue = ArrayBlockingQueue<ByteArray>(4)
            synchronized(lock) {
                if (monitorId != monitorSessionId || !monitorEnabled) {
                    track.release()
                    return
                }
                monitorTrack = track
                monitorQueue = queue
                monitorOutputChannels = captureChannels
                monitorActive = true
                monitorRoutedName = ""
                monitorError = ""
                monitorDroppedFrames = 0L
            }
            track.addOnRoutingChangedListener(
                AudioRouting.OnRoutingChangedListener { routing ->
                    val routed = (routing as? AudioTrack)?.routedDevice
                    if (routed != null) {
                        handleMonitorRouted(monitorId, routed, outputInfo, outputLabel)
                    }
                },
                mainHandler,
            )
            track.play()
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                track.release()
                throw IOException(I18n.s(R.string.s131))
            }
            val thread = Thread({
                monitorWriterLoop(monitorId, track, queue, outputInfo, outputLabel, captureChannels)
            }, "sinal-retorno")
            synchronized(lock) { monitorThread = thread }
            thread.start()
            notifyListeners(structural = true)
        } catch (e: Throwable) {
            noteDiagnostic(I18n.s(R.string.s132), e)
            synchronized(lock) {
                monitorActive = false
                monitorTrack = null
                monitorQueue = null
                monitorError = I18n.s(R.string.s133) +
                    (e.message ?: I18n.s(R.string.s097)) +
                    I18n.s(R.string.s113)
                monitorEnabled = false
                prefs().edit().putBoolean("retorno_ligado", false).apply()
            }
            notifyListeners(structural = true)
        }
    }

    private fun handleMonitorRouted(
        monitorId: Int,
        routed: AudioDeviceInfo,
        expected: AudioDeviceInfo?,
        expectedLabel: String,
    ) {
        if (expected != null && routed.id != expected.id) {
            val routedLabel = routed.productName?.toString()?.trim()
                ?.takeIf { it.isNotBlank() } ?: outputTypeLabel(routed.type)
            stopMonitorTrack(
                I18n.s(R.string.s134) + routedLabel +
                    I18n.s(R.string.s117) + expectedLabel +
                    I18n.s(R.string.s135),
                disable = true,
            )
            return
        }
        val label = synchronized(lock) {
            outputs.firstOrNull { it.deviceId == routed.id }?.let {
                it.name + " (" + it.typeLabel + ")"
            }
        } ?: run {
            val product = routed.productName?.toString()?.trim()
                ?.takeIf { it.isNotBlank() }
            if (product != null) {
                product + " (" + outputTypeLabel(routed.type) + ")"
            } else {
                outputTypeLabel(routed.type)
            }
        }
        val changed = synchronized(lock) {
            if (monitorId != monitorSessionId) {
                false
            } else {
                val was = monitorRoutedName
                monitorRoutedName = label
                was != label
            }
        }
        if (changed) notifyListeners(structural = true)
    }

    private fun monitorWriterLoop(
        monitorId: Int,
        track: AudioTrack,
        queue: ArrayBlockingQueue<ByteArray>,
        expected: AudioDeviceInfo?,
        expectedLabel: String,
        captureChannels: Int,
    ) {
        var routedCheckedAt = 0L
        try {
            while (synchronized(lock) {
                    monitorId == monitorSessionId && monitorActive
                }
            ) {
                val chunk = queue.poll(
                    100L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                )
                val now = SystemClock.elapsedRealtime()
                if (now - routedCheckedAt >= 250L) {
                    routedCheckedAt = now
                    synchronized(lock) {
                        monitorMediaVolumePercent = readMediaVolumePercent()
                    }
                    val routed = try {
                        track.routedDevice
                    } catch (_: Exception) {
                        null
                    }
                    if (routed != null) {
                        handleMonitorRouted(
                            monitorId,
                            routed,
                            expected,
                            expectedLabel,
                        )
                    }
                }
                if (chunk == null) continue
                var offset = 0
                while (offset < chunk.size && synchronized(lock) {
                        monitorId == monitorSessionId && monitorActive
                    }
                ) {
                    val written = track.write(
                        chunk,
                        offset,
                        chunk.size - offset,
                        AudioTrack.WRITE_NON_BLOCKING,
                    )
                    if (written < 0) {
                        throw IOException(I18n.s(R.string.s136, written))
                    }
                    if (written > 0) {
                        synchronized(lock) {
                            monitorWrittenFrames +=
                                (written / (captureChannels * 2)).toLong()
                        }
                    }
                    if (written == 0) {
                        Thread.sleep(5L)
                    } else {
                        offset += written
                    }
                }
            }
        } catch (e: Exception) {
            if (synchronized(lock) { monitorId == monitorSessionId && monitorActive }) {
                stopMonitorTrack(
                    I18n.s(R.string.s137) + (e.message ?: I18n.s(R.string.s138)) +
                        I18n.s(R.string.s139),
                    disable = true,
                )
            }
        }
    }

    private fun stopMonitorTrack(reason: String, disable: Boolean) {
        val track: AudioTrack?
        synchronized(lock) {
            monitorSessionId += 1
            monitorActive = false
            monitorRoutedName = ""
            monitorPreferredName = ""
            monitorPreferredKey = ""
            if (reason.isNotBlank()) monitorError = reason
            if (disable) {
                monitorEnabled = false
                if (appContext != null) {
                    prefs().edit().putBoolean("retorno_ligado", false).apply()
                }
            }
            track = monitorTrack
            monitorTrack = null
            monitorQueue = null
            monitorThread = null
            monitorOutputChannels = 0
        }
        returnFirstQueue.clear()
        returnSecondQueue.clear()
        try {
            track?.pause()
            track?.flush()
            track?.stop()
        } catch (_: Exception) {
        }
        try {
            track?.release()
        } catch (_: Exception) {
        }
        notifyListeners(structural = true)
    }

    private fun offerMonitorChunk(
        track: Int,
        buffer: ByteArray,
        length: Int,
        frameBytes: Int,
    ) {
        val queue: ArrayBlockingQueue<ByteArray>
        val volume: Int
        val source: Int
        val otherReady: Boolean
        synchronized(lock) {
            if (!monitorEnabled || !monitorActive) return
            queue = monitorQueue ?: return
            volume = monitorVolumePercent
            source = monitorSource
            otherReady = if (track == 1) {
                secondMonitoring && secondRoutedVerified
            } else {
                monitoring && routedVerified
            }
            if (source == 1 && track != 1) return
            if (source == 2 && track != 2) return
        }
        try {
            if (source != 3) {
                val copy = RustCore.applyGain(buffer, length, volume)
                enqueueReturnChunk(queue, copy, length / frameBytes)
                return
            }
            // As duas no retorno: mistura só da cópia ouvida,
            // em estéreo, com saturação no Rust. Os blocos
            // originais já foram para os WAV separados.
            val raw = buffer.copyOf(length)
            val trackChannels = frameBytes / 2
            if (!otherReady) {
                val solo = if (track == 1) {
                    RustCore.mixReturn(
                        raw, raw.size, trackChannels,
                        ByteArray(0), 0, 1, volume,
                    )
                } else {
                    RustCore.mixReturn(
                        ByteArray(0), 0, 1,
                        raw, raw.size, trackChannels, volume,
                    )
                }
                if (solo.isNotEmpty()) {
                    enqueueReturnChunk(queue, solo, solo.size / 4)
                }
                return
            }
            synchronized(returnFirstQueue) {
                if (track == 1) {
                    returnFirstChannels = trackChannels
                    if (!returnFirstQueue.offer(raw)) {
                        returnFirstQueue.poll()
                        synchronized(lock) {
                            monitorDroppedFrames +=
                                (length / frameBytes).toLong()
                        }
                        returnFirstQueue.offer(raw)
                    }
                } else {
                    returnSecondChannels = trackChannels
                    if (!returnSecondQueue.offer(raw)) {
                        returnSecondQueue.poll()
                        synchronized(lock) {
                            monitorDroppedFrames +=
                                (length / frameBytes).toLong()
                        }
                        returnSecondQueue.offer(raw)
                    }
                }
                while (returnFirstQueue.isNotEmpty() &&
                    returnSecondQueue.isNotEmpty()
                ) {
                    val first = returnFirstQueue.poll() ?: break
                    val second = returnSecondQueue.poll() ?: break
                    val mixed = RustCore.mixReturn(
                        first, first.size, returnFirstChannels,
                        second, second.size, returnSecondChannels,
                        volume,
                    )
                    if (mixed.isNotEmpty()) {
                        enqueueReturnChunk(queue, mixed, mixed.size / 4)
                    }
                }
            }
        } catch (failure: Throwable) {
            // Retorno nunca derruba a gravação.
            noteDiagnostic(I18n.s(R.string.s140), failure)
            stopMonitorTrack(
                I18n.s(R.string.s141) +
                    I18n.s(R.string.s103),
                disable = true,
            )
        }
    }

    private fun enqueueReturnChunk(
        queue: ArrayBlockingQueue<ByteArray>,
        chunk: ByteArray,
        frames: Int,
    ) {
        if (!queue.offer(chunk)) {
            queue.poll()
            synchronized(lock) {
                monitorDroppedFrames += frames.toLong()
            }
            queue.offer(chunk)
        }
    }

    fun calibrationFor(key: String): Double? {
        if (key.isBlank() || appContext == null) return null
        return try {
            val value = prefs().getFloat("calibracao_$key", -1f)
            if (value >= 0f) value.toDouble() else null
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s142), failure)
            null
        }
    }

    fun startMonitor() {
        try {
            synchronized(lock) { monitorDesired = true }
            // Lista fresca na abertura, na volta ao app e no
            // toque manual: entrada já ligada seleciona e
            // confirma sozinha, sem Atualizar lista.
            refreshDevices()
            startMonitorInternal()
            if (synchronized(lock) { secondEnabled }) {
                startSecondMonitorInternal()
            }
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s143), failure)
            synchronized(lock) {
                preparing = false
                monitoring = false
                error = I18n.s(R.string.s144) +
                    (failure.message ?: failure.javaClass.simpleName) + "."
            }
            notifyListeners(structural = true)
        }
    }

    /**
     * Captura pedida pelo retorno ligado, inclusive em
     * segundo plano com o serviço de pé. Não marca desejo da
     * tela: quem segura a captura é o retorno ligado.
     */
    fun startMonitorForReturn() {
        try {
            refreshDevices()
            startMonitorInternal()
            if (synchronized(lock) { secondEnabled }) {
                startSecondMonitorInternal()
            }
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s145), failure)
            notifyListeners(structural = true)
        }
    }

    private fun startMonitorInternal() {
        val info: AudioDeviceInfo
        val input: UsbInput
        val id: Int
        synchronized(lock) {
            if (monitoring || preparing) return
            val selected = devices.firstOrNull { it.key == selectedKey }
            val found = deviceInfos[selectedKey]
            if (selected == null || found == null) {
                error = if (devices.none { it.isUsb }) {
                    I18n.s(R.string.s146) +
                        I18n.s(R.string.s147) +
                        I18n.s(R.string.s148)
                } else {
                    I18n.s(R.string.s149)
                }
                notifyListeners(structural = true)
                return
            }
            if (!RustCore.available) {
                error = I18n.s(R.string.s150)
                notifyListeners(structural = true)
                return
            }
            input = selected
            info = found
            activeInputKey = selected.key
            activeDeviceId = selected.deviceId
            sessionId += 1
            id = sessionId
            preparing = true
            stopRequested = false
            error = ""
            message = ""
            routedVerified = false
            routedName = ""
            peakDb = -120.0
            rmsDb = -120.0
            peakHoldDb = -120.0
            clippingSamples = 0
        }
        notifyListeners(structural = true)
        val thread = Thread({ captureLoop(id, input, info) }, "sinal-captura")
        synchronized(lock) { captureThread = thread }
        thread.start()
    }

    fun stopMonitor() {
        try {
            synchronized(lock) { monitorDesired = false }
            // Retorno ligado ou gravação viva seguram a
            // captura em segundo plano. Sair da tela ou trocar
            // de aba não para o som.
            if (snapshot().recording || snapshot().monitorEnabled) return
            stopCapture()
            stopSecondCapture()
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s151), failure)
        }
    }

    private fun stopCapture() {
        val current: AudioRecord?
        synchronized(lock) {
            stopRequested = true
            calibrating = false
            current = recorder
        }
        try {
            current?.stop()
        } catch (_: Exception) {
        }
    }

    private fun stopSecondCapture() {
        val current: AudioRecord?
        synchronized(lock) {
            secondStopRequested = true
            current = secondRecorder
        }
        try {
            current?.stop()
        } catch (_: Exception) {
        }
    }

    private fun startSecondMonitorInternal() {
        val info: AudioDeviceInfo
        val input: UsbInput
        val id: Int
        synchronized(lock) {
            if (!secondEnabled || secondMonitoring || secondPreparing) {
                return
            }
            if (secondSelectedKey.isNotBlank() &&
                secondSelectedKey == selectedKey
            ) {
                secondError = I18n.s(R.string.s152) +
                    I18n.s(R.string.s153)
                notifyListeners(structural = true)
                return
            }
            val selected = devices.firstOrNull {
                it.key == secondSelectedKey
            }
            val found = deviceInfos[secondSelectedKey]
            if (selected == null || found == null) {
                secondError = I18n.s(R.string.s154) +
                    I18n.s(R.string.s155) +
                    I18n.s(R.string.s156)
                notifyListeners(structural = true)
                return
            }
            if (!RustCore.available) {
                secondError = I18n.s(R.string.s150)
                notifyListeners(structural = true)
                return
            }
            input = selected
            info = found
            activeSecondKey = selected.key
            activeSecondDeviceId = selected.deviceId
            secondSessionId += 1
            id = secondSessionId
            secondPreparing = true
            secondStopRequested = false
            secondError = ""
            secondRoutedVerified = false
            secondRoutedName = ""
            secondPeakDb = -120.0
            secondRmsDb = -120.0
            secondPeakHoldDb = -120.0
            secondClippingSamples = 0
        }
        notifyListeners(structural = true)
        val thread = Thread(
            { secondCaptureLoop(id, input, info) },
            "sinal-captura-faixa2",
        )
        synchronized(lock) { secondCaptureThread = thread }
        thread.start()
    }

    private fun failSecondSession(id: Int, reason: String) {
        synchronized(lock) {
            if (id != secondSessionId) return
            secondError = reason
            secondPreparing = false
            secondMonitoring = false
            secondRoutedVerified = false
        }
        if (snapshot().recording) {
            stopRecording(reason)
        }
        notifyListeners(structural = true)
    }

    /**
     * Conferência direta de captura silenciada pelo Android.
     * A documentação oficial expõe isClientSilenced na
     * configuração ativa da gravação a partir do Android 10:
     * quando outra captura tem prioridade, o sistema pode
     * entregar silêncio a esta. Ler isso é a fonte direta,
     * sem chutar pelo nível. Em Android mais antigo, vale o
     * aviso de silêncio absoluto suspeito.
     */
    private fun checkClientSilenced(record: AudioRecord, track: Int) {
        if (Build.VERSION.SDK_INT < 29) return
        val silenced = try {
            record.activeRecordingConfiguration?.isClientSilenced ?: false
        } catch (_: Throwable) {
            false
        }
        val changed = synchronized(lock) {
            if (track == 1) {
                val was = firstSilencedByAndroid
                firstSilencedByAndroid = silenced
                was != silenced
            } else {
                val was = secondSilencedByAndroid
                secondSilencedByAndroid = silenced
                was != silenced
            }
        }
        if (changed) updateSilenceWarning()
    }

    /**
     * Aviso honesto de silêncio, nunca gravar silêncio calado
     * sem avisar. Relato direto do Android vale na hora.
     * Silêncio absoluto por segundos numa faixa enquanto a
     * outra tem sinal, já gravando as duas, vira suspeita
     * dita como suspeita, porque aparelho sem som também
     * entrega zeros e só o teste real separa os dois casos.
     */
    private fun updateSilenceWarning() {
        val changed = synchronized(lock) {
            val warnings = mutableListOf<String>()
            if (firstSilencedByAndroid && monitoring) {
                warnings.add(
                    I18n.s(R.string.s157) +
                        I18n.s(R.string.s158) +
                        I18n.s(R.string.s159),
                )
            }
            if (secondEnabled && secondSilencedByAndroid &&
                secondMonitoring
            ) {
                warnings.add(
                    I18n.s(R.string.s157) +
                        I18n.s(R.string.s160) +
                        I18n.s(R.string.s159),
                )
            }
            if (warnings.isEmpty() && recording && recordingDual) {
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - recordStartedAt
                if (elapsed > 4000L) {
                    if (now - firstLastSignalAt > 3000L &&
                        now - secondLastSignalAt < 1000L
                    ) {
                        warnings.add(
                            I18n.s(R.string.s161) +
                                I18n.s(R.string.s162) +
                                I18n.s(R.string.s163) +
                                I18n.s(R.string.s164) +
                                I18n.s(R.string.s165),
                        )
                    }
                    if (now - secondLastSignalAt > 3000L &&
                        now - firstLastSignalAt < 1000L
                    ) {
                        warnings.add(
                            I18n.s(R.string.s166) +
                                I18n.s(R.string.s167) +
                                I18n.s(R.string.s163) +
                                I18n.s(R.string.s164) +
                                I18n.s(R.string.s168),
                        )
                    }
                }
            }
            val joined = warnings.joinToString("\n")
            val was = silenceWarning
            silenceWarning = joined
            was != joined
        }
        if (changed) notifyListeners(structural = true)
    }

    private fun failSession(id: Int, reason: String) {
        synchronized(lock) {
            if (id != sessionId) return
            error = reason
            preparing = false
            monitoring = false
            routedVerified = false
            calibrating = false
        }
        if (snapshot().recording) {
            stopRecording(reason)
        }
        notifyListeners(structural = true)
    }

    private fun disableEffects(session: Int): Pair<List<AudioEffect>, String> {
        val created = mutableListOf<AudioEffect>()
        val notes = mutableListOf<String>()
        fun handle(
            label: String,
            available: () -> Boolean,
            create: () -> AudioEffect?,
        ) {
            val isAvailable = try {
                available()
            } catch (failure: Throwable) {
                noteDiagnostic(I18n.s(R.string.s169, label), failure)
                false
            }
            if (!isAvailable) {
                notes.add(I18n.s(R.string.s170, label))
                return
            }
            try {
                val effect = create()
                if (effect == null) {
                    notes.add(I18n.s(R.string.s170, label))
                } else {
                    val wasEnabled = effect.enabled
                    effect.enabled = false
                    created.add(effect)
                    notes.add(
                        if (wasEnabled) {
                            I18n.s(R.string.s171, label)
                        } else {
                            I18n.s(R.string.s172, label)
                        },
                    )
                }
            } catch (failure: Throwable) {
                notes.add(I18n.s(R.string.s173, label))
                noteDiagnostic(I18n.s(R.string.s174, label), failure)
            }
        }
        handle(I18n.s(R.string.s175), { AutomaticGainControl.isAvailable() }) {
            AutomaticGainControl.create(session)
        }
        handle(I18n.s(R.string.s176), { NoiseSuppressor.isAvailable() }) {
            NoiseSuppressor.create(session)
        }
        handle(I18n.s(R.string.s177), { AcousticEchoCanceler.isAvailable() }) {
            AcousticEchoCanceler.create(session)
        }
        return created to notes.joinToString(" · ")
    }

    private fun captureLoop(id: Int, input: UsbInput, info: AudioDeviceInfo) {
        var record: AudioRecord? = null
        var sessionEffects: List<AudioEffect> = emptyList()
        try {
            val chosenChannels = when {
                input.channelCounts.contains(2) -> 2
                input.channelCounts.contains(1) -> 1
                input.channelCounts.isNotEmpty() -> input.channelCounts.max()
                else -> 2
            }.coerceIn(1, 2)
            val channelMask = if (chosenChannels == 2) {
                AudioFormat.CHANNEL_IN_STEREO
            } else {
                AudioFormat.CHANNEL_IN_MONO
            }
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuffer <= 0) {
                failSession(
                    id,
                    I18n.s(R.string.s178),
                )
                return
            }
            val manager = audioManager
            val unprocessed = manager?.getProperty(
                AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED,
            ) == "true"
            val source = if (unprocessed) {
                MediaRecorder.AudioSource.UNPROCESSED
            } else {
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            }
            val bufferSize = maxOf(minBuffer * 2, 4096 * chosenChannels * 2)
            val format = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(channelMask)
                .build()
            record = AudioRecord.Builder()
                .setAudioSource(source)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .build()
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                failSession(id, I18n.s(R.string.s179))
                return
            }
            if (!record.setPreferredDevice(info)) {
                failSession(id, I18n.s(R.string.s180))
                return
            }
            val (createdEffects, effectsText) = disableEffects(record.audioSessionId)
            sessionEffects = createdEffects
            synchronized(lock) {
                if (id != sessionId) return
                recorder = record
                effects = sessionEffects
                channels = chosenChannels
                actualSampleRate = record.sampleRate
                sourceLabel = if (unprocessed) {
                    I18n.s(R.string.s181)
                } else {
                    I18n.s(R.string.s182)
                }
                effectsLabel = effectsText
            }
            record.addOnRoutingChangedListener(
                AudioRouting.OnRoutingChangedListener { routing ->
                    val routed = (routing as? AudioRecord)?.routedDevice
                    synchronized(lock) {
                        if (id == sessionId && routed != null &&
                            routed.id != input.deviceId && routedVerified
                        ) {
                            error = I18n.s(R.string.s183) +
                                I18n.s(R.string.s184)
                        }
                    }
                    if (routed != null && routed.id != input.deviceId &&
                        snapshot().routedVerified
                    ) {
                        if (snapshot().recording) {
                            stopRecording(
                                I18n.s(R.string.s185) +
                                    I18n.s(R.string.s186),
                            )
                        }
                        stopCapture()
                        notifyListeners(structural = true)
                    }
                },
                mainHandler,
            )
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                failSession(id, I18n.s(R.string.s187))
                return
            }

            var routed: AudioDeviceInfo? = null
            val deadline = SystemClock.elapsedRealtime() + 1000L
            while (SystemClock.elapsedRealtime() < deadline) {
                routed = record.routedDevice
                if (routed != null) break
                if (synchronized(lock) { stopRequested }) break
                Thread.sleep(25L)
            }
            if (synchronized(lock) { stopRequested }) return
            if (routed == null) {
                failSession(
                    id,
                    I18n.s(R.string.s188) +
                        I18n.s(R.string.s189),
                )
                return
            }
            if (routed.id != input.deviceId) {
                val routedLabel = routed.productName?.toString()?.trim()
                    ?.takeIf { it.isNotBlank() } ?: I18n.s(R.string.s190)
                failSession(
                    id,
                    I18n.s(R.string.s191, routedLabel) +
                        I18n.s(R.string.s192, input.name),
                )
                return
            }
            synchronized(lock) {
                if (id != sessionId) return
                preparing = false
                monitoring = true
                routedVerified = true
                routedName = input.name
                firstSilencedByAndroid = false
                firstLastSignalAt = SystemClock.elapsedRealtime()
            }
            notifyListeners(structural = true)
            checkClientSilenced(record, track = 1)
            if (synchronized(lock) { monitorEnabled }) {
                maybeStartMonitorTrackIfReady()
                restartReturnTrackIfNeeded()
            }

            val chunkFrames = 1024
            val buffer = ByteArray(chunkFrames * chosenChannels * 2)
            var framesReadTotal = 0L
            var lastRoutingCheckAt = 0L
            while (true) {
                if (synchronized(lock) { stopRequested || id != sessionId }) break
                val read = record.read(buffer, 0, buffer.size)
                if (read < 0) {
                    if (!synchronized(lock) { stopRequested }) {
                        failSession(
                            id,
                            I18n.s(R.string.s193) +
                                I18n.s(R.string.s194, read),
                        )
                    }
                    break
                }
                if (read == 0) continue
                framesReadTotal += read / (chosenChannels * 2)
                val level = RustCore.analyze(buffer, read)
                var structural = false
                synchronized(lock) {
                    peakDb = level.peakDb
                    rmsDb = level.rmsDb
                    val now = SystemClock.elapsedRealtime()
                    if (level.peakDb >= peakHoldDb || now - peakHoldAt > 1500L) {
                        peakHoldDb = level.peakDb
                        peakHoldAt = now
                    }
                    clippingSamples += level.clippingSamples
                    if (level.peakLinear > 0.0) {
                        firstLastSignalAt = now
                    }
                    if (recording) {
                        elapsedMs = now - recordStartedAt
                    }
                }
                noteWave(track = 1, level.peakLinear)
                writeChunk(track = 1, buffer, read)
                offerMonitorChunk(
                    track = 1,
                    buffer,
                    read,
                    chosenChannels * 2,
                )
                // Conferência contínua do roteamento real e
                // de captura silenciada, nas duas faixas. O
                // listener de roteamento continua, esta leitura
                // cobre troca que ele não avisar.
                val checkNow = SystemClock.elapsedRealtime()
                if (checkNow - lastRoutingCheckAt >= 500L) {
                    lastRoutingCheckAt = checkNow
                    checkClientSilenced(record, track = 1)
                    updateSilenceWarning()
                    val routedNow = try {
                        record.routedDevice
                    } catch (_: Throwable) {
                        null
                    }
                    if (routedNow != null &&
                        routedNow.id != input.deviceId
                    ) {
                        val label = routedNow.productName?.toString()
                            ?.trim()?.takeIf { it.isNotBlank() }
                            ?: I18n.s(R.string.s190)
                        failSession(
                            id,
                            I18n.s(R.string.s195, label) +
                                I18n.s(R.string.s196, input.name) +
                                I18n.s(R.string.s197),
                        )
                        break
                    }
                }
                collectCalibrationSample(record, framesReadTotal)?.let {
                    structural = it
                }
                val now = SystemClock.elapsedRealtime()
                if (structural || now - lastNotifyAt >= 50L) {
                    lastNotifyAt = now
                    notifyListeners(structural = structural)
                }
            }
        } catch (e: SecurityException) {
            // Permissão revogada encerra também o retorno.
            synchronized(lock) {
                monitorEnabled = false
                if (appContext != null) {
                    prefs().edit()
                        .putBoolean("retorno_ligado", false).apply()
                }
            }
            failSession(id, I18n.s(R.string.s198))
        } catch (e: Throwable) {
            noteDiagnostic(I18n.s(R.string.s199), e)
            if (!synchronized(lock) { stopRequested }) {
                failSession(
                    id,
                    I18n.s(R.string.s200) + (e.message ?: I18n.s(R.string.s097)) + ".",
                )
            }
        } finally {
            try {
                record?.stop()
            } catch (_: Exception) {
            }
            try {
                record?.release()
            } catch (_: Exception) {
            }
            for (effect in sessionEffects) {
                try {
                    effect.release()
                } catch (_: Exception) {
                }
            }
            // Retorno ouvindo só a faixa 2, ou as duas com a
            // faixa 2 viva, continua sem a faixa 1.
            val keepReturn = synchronized(lock) {
                monitorSource == 2 && secondMonitoring &&
                    secondRoutedVerified ||
                    monitorSource == 3 && secondMonitoring &&
                    secondRoutedVerified
            }
            if (!keepReturn) {
                stopMonitorTrack("", disable = false)
            }
            synchronized(lock) {
                if (id == sessionId) {
                    recorder = null
                    effects = emptyList()
                    preparing = false
                    monitoring = false
                    routedVerified = false
                    calibrating = false
                    peakDb = -120.0
                    rmsDb = -120.0
                    firstSilencedByAndroid = false
                }
            }
            updateSilenceWarning()
            notifyListeners(structural = true)
            // Desconexão com outra entrada restante, ou
            // reconexão com id novo durante o fechamento da
            // sessão velha: retoma o monitor sozinho. Falha de
            // roteamento na mesma entrada não entra aqui, para
            // não virar laço de tentativas.
            val resume = synchronized(lock) {
                val active = devices.firstOrNull { it.key == selectedKey }
                (monitorDesired || monitorEnabled) &&
                    !recording && active != null &&
                    (active.key != input.key ||
                        active.deviceId != input.deviceId)
            }
            if (resume) {
                mainHandler.postDelayed({ maybeStartDesiredMonitor() }, 150L)
            }
        }
    }

    /**
     * Captura da faixa 2, separada da faixa 1 do começo ao
     * fim: AudioRecord próprio fixado no segundo aparelho,
     * fonte crua quando o aparelho declara, efeitos de voz
     * desligados, roteamento real conferido na partida e
     * durante, medidor próprio e WAV próprio. Falha de
     * roteamento ou leitura aqui fecha a sessão inteira com
     * o motivo na tela, nunca grava o aparelho errado nem
     * silêncio calado fingindo ser a faixa 2.
     */
    private fun secondCaptureLoop(
        id: Int,
        input: UsbInput,
        info: AudioDeviceInfo,
    ) {
        var record: AudioRecord? = null
        var sessionEffects: List<AudioEffect> = emptyList()
        try {
            val chosenChannels = when {
                input.channelCounts.contains(2) -> 2
                input.channelCounts.contains(1) -> 1
                input.channelCounts.isNotEmpty() -> input.channelCounts.max()
                else -> 2
            }.coerceIn(1, 2)
            val channelMask = if (chosenChannels == 2) {
                AudioFormat.CHANNEL_IN_STEREO
            } else {
                AudioFormat.CHANNEL_IN_MONO
            }
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuffer <= 0) {
                failSecondSession(
                    id,
                    I18n.s(R.string.s201) +
                        I18n.s(R.string.s202),
                )
                return
            }
            val manager = audioManager
            val unprocessed = manager?.getProperty(
                AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED,
            ) == "true"
            val source = if (unprocessed) {
                MediaRecorder.AudioSource.UNPROCESSED
            } else {
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            }
            val bufferSize = maxOf(minBuffer * 2, 4096 * chosenChannels * 2)
            val format = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(channelMask)
                .build()
            record = AudioRecord.Builder()
                .setAudioSource(source)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .build()
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                failSecondSession(
                    id,
                    I18n.s(R.string.s203),
                )
                return
            }
            if (!record.setPreferredDevice(info)) {
                failSecondSession(
                    id,
                    I18n.s(R.string.s204),
                )
                return
            }
            val (createdEffects, effectsText) =
                disableEffects(record.audioSessionId)
            sessionEffects = createdEffects
            synchronized(lock) {
                if (id != secondSessionId) return
                secondRecorder = record
                secondEffects = sessionEffects
                secondChannels = chosenChannels
                secondActualSampleRate = record.sampleRate
                secondSourceLabel = if (unprocessed) {
                    I18n.s(R.string.s181)
                } else {
                    I18n.s(R.string.s182)
                }
                secondEffectsLabel = effectsText
            }
            record.addOnRoutingChangedListener(
                AudioRouting.OnRoutingChangedListener { routing ->
                    val routed = (routing as? AudioRecord)?.routedDevice
                    if (routed != null && routed.id != input.deviceId &&
                        snapshot().secondRoutedVerified
                    ) {
                        failSecondSession(
                            id,
                            I18n.s(R.string.s205) +
                                I18n.s(R.string.s206) +
                                I18n.s(R.string.s207),
                        )
                        stopSecondCapture()
                    }
                },
                mainHandler,
            )
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                failSecondSession(
                    id,
                    I18n.s(R.string.s208),
                )
                return
            }
            var routed: AudioDeviceInfo? = null
            val deadline = SystemClock.elapsedRealtime() + 1000L
            while (SystemClock.elapsedRealtime() < deadline) {
                routed = record.routedDevice
                if (routed != null) break
                if (synchronized(lock) { secondStopRequested }) break
                Thread.sleep(25L)
            }
            if (synchronized(lock) { secondStopRequested }) return
            if (routed == null) {
                failSecondSession(
                    id,
                    I18n.s(R.string.s209) +
                        I18n.s(R.string.s210),
                )
                return
            }
            if (routed.id != input.deviceId) {
                val routedLabel = routed.productName?.toString()?.trim()
                    ?.takeIf { it.isNotBlank() } ?: I18n.s(R.string.s211)
                failSecondSession(
                    id,
                    I18n.s(R.string.s212, routedLabel) +
                        I18n.s(R.string.s213, input.name) +
                        I18n.s(R.string.s214),
                )
                return
            }
            synchronized(lock) {
                if (id != secondSessionId) return
                secondPreparing = false
                secondMonitoring = true
                secondRoutedVerified = true
                secondRoutedName = input.name
                secondSilencedByAndroid = false
                secondLastSignalAt = SystemClock.elapsedRealtime()
            }
            notifyListeners(structural = true)
            checkClientSilenced(record, track = 2)
            if (synchronized(lock) { monitorEnabled }) {
                maybeStartMonitorTrackIfReady()
                restartReturnTrackIfNeeded()
            }
            val chunkFrames = 1024
            val buffer = ByteArray(chunkFrames * chosenChannels * 2)
            var lastRoutingCheckAt = 0L
            while (true) {
                if (synchronized(lock) {
                        secondStopRequested || id != secondSessionId
                    }
                ) {
                    break
                }
                val read = record.read(buffer, 0, buffer.size)
                if (read < 0) {
                    if (!synchronized(lock) { secondStopRequested }) {
                        failSecondSession(
                            id,
                            I18n.s(R.string.s215) +
                                I18n.s(R.string.s194, read),
                        )
                    }
                    break
                }
                if (read == 0) continue
                val level = RustCore.analyze(buffer, read)
                synchronized(lock) {
                    secondPeakDb = level.peakDb
                    secondRmsDb = level.rmsDb
                    val now = SystemClock.elapsedRealtime()
                    if (level.peakDb >= secondPeakHoldDb ||
                        now - secondPeakHoldAt > 1500L
                    ) {
                        secondPeakHoldDb = level.peakDb
                        secondPeakHoldAt = now
                    }
                    secondClippingSamples += level.clippingSamples
                    if (level.peakLinear > 0.0) {
                        secondLastSignalAt = now
                    }
                }
                noteWave(track = 2, level.peakLinear)
                writeChunk(track = 2, buffer, read)
                offerMonitorChunk(
                    track = 2,
                    buffer,
                    read,
                    chosenChannels * 2,
                )
                val checkNow = SystemClock.elapsedRealtime()
                if (checkNow - lastRoutingCheckAt >= 500L) {
                    lastRoutingCheckAt = checkNow
                    checkClientSilenced(record, track = 2)
                    updateSilenceWarning()
                    val routedNow = try {
                        record.routedDevice
                    } catch (_: Throwable) {
                        null
                    }
                    if (routedNow != null &&
                        routedNow.id != input.deviceId
                    ) {
                        val label = routedNow.productName?.toString()
                            ?.trim()?.takeIf { it.isNotBlank() }
                            ?: I18n.s(R.string.s211)
                        failSecondSession(
                            id,
                            I18n.s(R.string.s216, label) +
                                I18n.s(R.string.s196, input.name) +
                                I18n.s(R.string.s197),
                        )
                        break
                    }
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastNotifyAt >= 50L) {
                    lastNotifyAt = now
                    notifyListeners(structural = false)
                }
            }
        } catch (e: SecurityException) {
            synchronized(lock) {
                monitorEnabled = false
                if (appContext != null) {
                    prefs().edit()
                        .putBoolean("retorno_ligado", false).apply()
                }
            }
            failSecondSession(
                id,
                I18n.s(R.string.s217),
            )
        } catch (e: Throwable) {
            noteDiagnostic(I18n.s(R.string.s218), e)
            if (!synchronized(lock) { secondStopRequested }) {
                failSecondSession(
                    id,
                    I18n.s(R.string.s219) +
                        (e.message ?: I18n.s(R.string.s097)) + ".",
                )
            }
        } finally {
            try {
                record?.stop()
            } catch (_: Exception) {
            }
            try {
                record?.release()
            } catch (_: Exception) {
            }
            for (effect in sessionEffects) {
                try {
                    effect.release()
                } catch (_: Exception) {
                }
            }
            val keepReturn = synchronized(lock) {
                monitorSource == 1 && monitoring && routedVerified ||
                    monitorSource == 3 && monitoring && routedVerified
            }
            if (!keepReturn) {
                stopMonitorTrack("", disable = false)
            }
            synchronized(lock) {
                if (id == secondSessionId) {
                    secondRecorder = null
                    secondEffects = emptyList()
                    secondPreparing = false
                    secondMonitoring = false
                    secondRoutedVerified = false
                    secondPeakDb = -120.0
                    secondRmsDb = -120.0
                    secondSilencedByAndroid = false
                }
            }
            updateSilenceWarning()
            notifyListeners(structural = true)
            val resume = synchronized(lock) {
                val active = devices.firstOrNull {
                    it.key == secondSelectedKey
                }
                secondEnabled &&
                    (monitorDesired || monitorEnabled) &&
                    !recording && active != null &&
                    active.key != selectedKey &&
                    (active.key != input.key ||
                        active.deviceId != input.deviceId)
            }
            if (resume) {
                mainHandler.postDelayed({ maybeStartDesiredMonitor() }, 150L)
            }
        }
    }

    /**
     * Pico real do bloco capturado para a onda. Ao vivo vira
     * coluna a cada 90 ms, rolando as últimas 72. Gravando,
     * guarda o maior pico de cada 250 ms para a biblioteca
     * desenhar a onda da gravação. Só leitura: o PCM que vai
     * para o WAV não muda em nada.
     */
    private fun noteWave(track: Int, peakLinear: Double) {
        val peak = peakLinear.toFloat().coerceIn(0f, 1f)
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (track == 1) {
                wavePending1 = maxOf(wavePending1, peak)
                if (now - waveLastAt1 >= 90L) {
                    waveLastAt1 = now
                    liveWave1.addLast(wavePending1)
                    wavePending1 = 0f
                    while (liveWave1.size > 72) liveWave1.removeFirst()
                }
                if (recording) {
                    peakBucket1 = maxOf(peakBucket1, peak)
                    if (peakBucketAt1 == 0L) peakBucketAt1 = now
                    if (now - peakBucketAt1 >= 250L) {
                        recordingPeaks1.add(peakBucket1)
                        peakBucket1 = 0f
                        peakBucketAt1 = now
                    }
                }
            } else {
                wavePending2 = maxOf(wavePending2, peak)
                if (now - waveLastAt2 >= 90L) {
                    waveLastAt2 = now
                    liveWave2.addLast(wavePending2)
                    wavePending2 = 0f
                    while (liveWave2.size > 72) liveWave2.removeFirst()
                }
                if (recording) {
                    peakBucket2 = maxOf(peakBucket2, peak)
                    if (peakBucketAt2 == 0L) peakBucketAt2 = now
                    if (now - peakBucketAt2 >= 250L) {
                        recordingPeaks2.add(peakBucket2)
                        peakBucket2 = 0f
                        peakBucketAt2 = now
                    }
                }
            }
        }
    }

    private fun writeChunk(track: Int, buffer: ByteArray, length: Int) {
        var traceFirstBlock = false
        synchronized(writerLock) {
            val current = (if (track == 1) writer else writer2) ?: return
            if (!synchronized(lock) { recording }) return
            try {
                var offset = 0
                var remaining = length
                if (current.trimBytesRemaining > 0L) {
                    val skipped = minOf(current.trimBytesRemaining, remaining.toLong())
                    offset += skipped.toInt()
                    remaining -= skipped.toInt()
                    current.trimBytesRemaining -= skipped
                }
                if (remaining > 0) {
                    current.stream.write(buffer, offset, remaining)
                    current.dataBytes += remaining
                    val total = listOfNotNull(writer, writer2)
                        .sumOf { it.dataBytes + 44L }
                    synchronized(lock) { bytesWritten = total }
                    if (!current.firstBlockTraced) {
                        current.firstBlockTraced = true
                        traceFirstBlock = true
                    }
                }
            } catch (e: Throwable) {
                noteDiagnostic(I18n.s(R.string.s220, track), e)
                synchronized(lock) {
                    error = I18n.s(R.string.s221, track) +
                        (e.message ?: I18n.s(R.string.s222)) + "."
                }
                stopRecording(error)
            }
        }
        if (traceFirstBlock) {
            appContext?.let {
                RecordingTrace.mark(
                    it,
                    I18n.s(R.string.s223, track),
                )
            }
        }
    }

    fun startRecording(compensationMs: Long, direct: Boolean = false): Boolean {
        val ctx = appContext ?: return false
        val dual: Boolean
        val firstChannels: Int
        val secondChannelCount: Int
        synchronized(lock) {
            if (recording) return true
            if (!monitoring || !routedVerified) {
                error = I18n.s(R.string.s224) +
                    I18n.s(R.string.s225)
                notifyListeners(structural = true)
                RecordingTrace.markFailed(
                    ctx,
                    I18n.s(R.string.s226),
                    error,
                )
                return false
            }
            if (secondEnabled &&
                (!secondMonitoring || !secondRoutedVerified)
            ) {
                // Faixa 2 ligada sem confirmação nunca vira
                // gravação de uma faixa só em silêncio.
                error = I18n.s(R.string.s227) +
                    I18n.s(R.string.s228) +
                    I18n.s(R.string.s229)
                secondError = error
                notifyListeners(structural = true)
                RecordingTrace.markFailed(
                    ctx,
                    I18n.s(R.string.s230),
                    error,
                )
                return false
            }
            if (secondEnabled && selectedKey == secondSelectedKey) {
                error = I18n.s(R.string.s152) +
                    I18n.s(R.string.s231)
                notifyListeners(structural = true)
                return false
            }
            dual = secondEnabled
            firstChannels = channels
            secondChannelCount = secondChannels
        }
        val opened = mutableListOf<Writer>()
        return try {
            val dir = RecordingStore.directory(ctx)
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                .format(Date())
            var suffix = 0
            var targets: List<File>
            while (true) {
                val names = if (dual) {
                    listOf(
                        RustCore.sessionFileName(stamp, suffix, 1),
                        RustCore.sessionFileName(stamp, suffix, 2),
                    )
                } else {
                    listOf(RustCore.sessionFileName(stamp, suffix, 0))
                }
                if (names.any { it == null }) {
                    throw IOException(I18n.s(R.string.s232))
                }
                targets = names.map { File(dir, it!!) }
                val collision = targets.any {
                    it.exists() || File(dir, it.name + ".part").exists()
                }
                if (!collision) break
                suffix = if (suffix == 0) 2 else suffix + 1
            }
            val (trimFrames, padFrames) = RustCore.compensation(
                compensationMs,
                SAMPLE_RATE,
            )
            fun openWriter(target: File, writerChannels: Int): Writer {
                val partial = File(dir, target.name + ".part")
                val stream = FileOutputStream(partial)
                try {
                    val header = RustCore.wavHeader(
                        writerChannels,
                        SAMPLE_RATE,
                        0L,
                    ) ?: throw IOException(
                        I18n.s(R.string.s233),
                    )
                    stream.write(header)
                    var dataBytes = 0L
                    if (padFrames > 0L) {
                        // Mesma compensação nas duas faixas para
                        // manter o alinhamento entre elas.
                        val silence = ByteArray(8192)
                        var remaining = padFrames * writerChannels * 2L
                        while (remaining > 0L) {
                            val chunk = minOf(
                                remaining,
                                silence.size.toLong(),
                            ).toInt()
                            stream.write(silence, 0, chunk)
                            remaining -= chunk
                            dataBytes += chunk
                        }
                    }
                    return Writer(
                        partial = partial,
                        target = target,
                        stream = stream,
                        channels = writerChannels,
                        trimBytesRemaining =
                            trimFrames * writerChannels * 2L,
                        dataBytes = dataBytes,
                    )
                } catch (failure: Throwable) {
                    try {
                        stream.close()
                    } catch (_: Throwable) {
                    }
                    try {
                        partial.delete()
                    } catch (_: Throwable) {
                    }
                    throw failure
                }
            }
            opened.add(openWriter(targets[0], firstChannels))
            if (dual) {
                opened.add(openWriter(targets[1], secondChannelCount))
            }
            RecordingTrace.mark(
                ctx,
                if (dual) {
                    I18n.s(R.string.s234)
                } else {
                    I18n.s(R.string.s235)
                },
            )
            synchronized(writerLock) {
                writer = opened[0]
                writer2 = if (dual) opened[1] else null
            }
            synchronized(lock) {
                recordingPeaks1.clear()
                recordingPeaks2.clear()
                peakBucket1 = 0f
                peakBucket2 = 0f
                peakBucketAt1 = 0L
                peakBucketAt2 = 0L
                recordingCompensationMs = compensationMs
                recording = true
                markersMs = mutableListOf()
                recordingDual = dual
                directRecording = direct
                serviceFailed = false
                recordingIssue = ""
                recordStartedAt = SystemClock.elapsedRealtime()
                firstLastSignalAt = recordStartedAt
                secondLastSignalAt = recordStartedAt
                silenceWarning = ""
                elapsedMs = 0L
                bytesWritten = opened.sumOf { it.dataBytes + 44L }
                clippingSamples = 0
                secondClippingSamples = 0
                peakHoldDb = -120.0
                secondPeakHoldDb = -120.0
                error = ""
                secondError = ""
                message = when {
                    direct && dual ->
                        I18n.s(R.string.s236) +
                            I18n.s(R.string.s237) +
                            I18n.s(R.string.s238)
                    direct -> I18n.s(R.string.s239) +
                        I18n.s(R.string.s240)
                    dual && compensationMs != 0L ->
                        I18n.s(R.string.s241) +
                            I18n.s(R.string.s242) +
                            I18n.s(R.string.s243, compensationMs)
                    dual ->
                        I18n.s(R.string.s241) +
                            I18n.s(R.string.s244)
                    compensationMs != 0L ->
                        I18n.s(R.string.s245, compensationMs)
                    else -> I18n.s(R.string.s246)
                }
            }
            RecordingTrace.mark(
                ctx,
                if (direct) {
                    I18n.s(R.string.s247)
                } else {
                    I18n.s(R.string.s248)
                },
            )
            notifyListeners(structural = true)
            // Guia armada entra junto, ou após a contagem com
            // a gravação já rodando. Falha dela não desfaz a
            // gravação que acabou de começar.
            startGuideForRecording()
            true
        } catch (e: Throwable) {
            val installed = synchronized(writerLock) {
                writer != null || writer2 != null
            }
            if (!installed) {
                for (current in opened) {
                    try {
                        current.stream.close()
                    } catch (_: Throwable) {
                    }
                    try {
                        current.partial.delete()
                    } catch (_: Throwable) {
                    }
                }
            }
            RecordingTrace.markFailed(ctx, I18n.s(R.string.s249), e)
            noteDiagnostic(I18n.s(R.string.s249), e)
            synchronized(lock) {
                error = I18n.s(R.string.s250) +
                    (e.message ?: I18n.s(R.string.s097)) + "."
            }
            notifyListeners(structural = true)
            false
        }
    }

    fun stopRecording(reason: String = ""): File? {
        val wasActive = synchronized(lock) {
            recording || writer != null || writer2 != null
        }
        if (!wasActive) return null
        // Parar a gravação para a guia junto, inclusive pela
        // notificação, que passa por este mesmo caminho.
        stopGuideForRecording()
        appContext?.let { RecordingTrace.mark(it, I18n.s(R.string.s251)) }
        synchronized(lock) {
            recording = false
            directRecording = false
            elapsedMs = if (recordStartedAt > 0L) {
                SystemClock.elapsedRealtime() - recordStartedAt
            } else {
                elapsedMs
            }
            if (reason.isNotBlank()) error = reason
        }
        appContext?.let { RecordingTrace.mark(it, I18n.s(R.string.s252)) }
        synchronized(writerLock) {
            val currents = listOfNotNull(
                writer?.let { 1 to it },
                writer2?.let { 2 to it },
            )
            writer = null
            writer2 = null
            if (currents.isEmpty()) {
                synchronized(lock) { recordingDual = false }
                appContext?.let {
                    RecordingTrace.markClean(
                        it,
                        I18n.s(R.string.s253),
                    )
                }
                return null
            }
            val saved = mutableListOf<Pair<Int, File>>()
            val emptyTracks = mutableListOf<Int>()
            var failure: Throwable? = null
            for ((track, current) in currents) {
                try {
                    current.stream.flush()
                    current.stream.close()
                    if (current.dataBytes <= 0L) {
                        current.partial.delete()
                        emptyTracks.add(track)
                        continue
                    }
                    val header = RustCore.wavHeader(
                        current.channels,
                        SAMPLE_RATE,
                        current.dataBytes,
                    ) ?: throw IOException(
                        I18n.s(R.string.s254),
                    )
                    RandomAccessFile(current.partial, "rw").use { raf ->
                        raf.setLength(44L + current.dataBytes)
                        raf.seek(0L)
                        raf.write(header)
                    }
                    if (!current.partial.renameTo(current.target)) {
                        throw IOException(
                            I18n.s(R.string.s255),
                        )
                    }
                    saved.add(track to current.target)
                    try {
                        val peaks = synchronized(lock) {
                            val source = if (track == 1) {
                                recordingPeaks1.toMutableList().apply {
                                    add(peakBucket1)
                                }
                            } else {
                                recordingPeaks2.toMutableList().apply {
                                    add(peakBucket2)
                                }
                            }
                            val buckets = (
                                kotlin.math.abs(recordingCompensationMs) /
                                    250L
                                ).toInt()
                            when {
                                recordingCompensationMs > 0L ->
                                    source.drop(buckets)
                                recordingCompensationMs < 0L ->
                                    List(buckets) { 0f } + source
                                else -> source
                            }
                        }
                        if (peaks.isNotEmpty()) {
                            RecordingStore.writePeaks(
                                current.target,
                                peaks,
                            )
                        }
                    } catch (_: Throwable) {
                        // Onda guardada é apoio da biblioteca.
                        // Falha nela nunca desfaz o WAV salvo.
                    }
                    try {
                        val markers = synchronized(lock) {
                            markersMs.toList()
                        }
                        if (markers.isNotEmpty()) {
                            RecordingStore.writeMarkers(
                                current.target,
                                markers,
                            )
                        }
                    } catch (_: Throwable) {
                    }
                } catch (e: Throwable) {
                    if (failure == null) failure = e
                    noteDiagnostic(
                        I18n.s(R.string.s256, track),
                        e,
                    )
                }
            }
            synchronized(lock) {
                recordingDual = false
                if (saved.isNotEmpty()) {
                    lastRecordingPath = saved.first().second.absolutePath
                    lastRecordingPaths = saved.map {
                        it.second.absolutePath
                    }
                    bytesWritten = saved.sumOf { it.second.length() }
                } else {
                    bytesWritten = 0L
                }
                when {
                    failure != null -> {
                        error = I18n.s(R.string.s257) +
                            I18n.s(R.string.s258) +
                            (failure.message ?: I18n.s(R.string.s259)) + "." +
                            if (saved.isNotEmpty()) {
                                I18n.s(R.string.s260) + saved.joinToString(", ") {
                                    it.second.name
                                } + "."
                            } else {
                                ""
                            }
                    }
                    saved.isEmpty() -> {
                        if (error.isBlank()) {
                            error = I18n.s(R.string.s261)
                        }
                    }
                    emptyTracks.isNotEmpty() && reason.isBlank() -> {
                        error = I18n.s(R.string.s262) +
                            emptyTracks.joinToString(", ") +
                            I18n.s(R.string.s263) +
                            saved.joinToString(", ") { it.second.name } +
                            "."
                    }
                    reason.isBlank() -> {
                        message = if (saved.size > 1) {
                            I18n.s(R.string.s264) +
                                saved.joinToString(", ") {
                                    it.second.name
                                } + "."
                        } else {
                            I18n.s(R.string.s265, saved.first().second.name)
                        }
                    }
                }
            }
            if (failure != null) {
                appContext?.let {
                    RecordingTrace.mark(it, I18n.s(R.string.s266))
                }
            } else {
                appContext?.let {
                    RecordingTrace.markClean(
                        it,
                        if (saved.size > 1) {
                            I18n.s(R.string.s267) +
                                I18n.s(R.string.s268)
                        } else {
                            I18n.s(R.string.s269)
                        },
                    )
                }
            }
            notifyListeners(structural = true)
            return saved.firstOrNull()?.second
        }
    }

    fun startCalibration() {
        try {
            startCalibrationInternal()
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s270), failure)
            notifyListeners(structural = true)
        }
    }

    private fun startCalibrationInternal() {
        synchronized(lock) {
            if (!monitoring || !routedVerified) {
                calibrationMessage =
                    I18n.s(R.string.s271)
                notifyListeners(structural = true)
                return
            }
            if (recording) {
                calibrationMessage = I18n.s(R.string.s272)
                notifyListeners(structural = true)
                return
            }
            calibrating = true
            calibrationSamples = mutableListOf()
            calibrationEndsAt = SystemClock.elapsedRealtime() + 3000L
            lastCalibrationSampleAt = 0L
            calibrationMessage = I18n.s(R.string.s273)
        }
        notifyListeners(structural = true)
    }

    /** Devolve true quando a calibração terminou nesta chamada. */
    private fun collectCalibrationSample(
        record: AudioRecord,
        framesReadTotal: Long,
    ): Boolean? {
        val now = SystemClock.elapsedRealtime()
        val active: Boolean
        val finished: Boolean
        synchronized(lock) {
            active = calibrating
            finished = calibrating && now >= calibrationEndsAt
        }
        if (!active) return null
        if (!finished) {
            if (now - lastCalibrationSampleAt < 100L) return false
            lastCalibrationSampleAt = now
            val timestamp = AudioTimestamp()
            val result = try {
                record.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC)
            } catch (_: Exception) {
                AudioRecord.ERROR
            }
            if (result == AudioRecord.SUCCESS && timestamp.framePosition >= 0L) {
                val latestFrameTime = timestamp.nanoTime +
                    (framesReadTotal - timestamp.framePosition) *
                    1_000_000_000L / SAMPLE_RATE
                val sampleMs = (System.nanoTime() - latestFrameTime) / 1_000_000.0
                synchronized(lock) { calibrationSamples.add(sampleMs) }
            }
            return false
        }
        val samples = synchronized(lock) {
            calibrating = false
            calibrationSamples.toList()
        }
        val median = RustCore.medianLatency(samples)
        synchronized(lock) {
            if (median == null) {
                calibrationMessage =
                    I18n.s(R.string.s274) +
                        I18n.s(R.string.s275)
            } else {
                prefs().edit()
                    .putFloat("calibracao_$selectedKey", median.toFloat())
                    .apply()
                calibrationMessage = String.format(
                    Locale("pt", "BR"),
                    I18n.s(R.string.s276) +
                        I18n.s(R.string.s277),
                    median,
                    samples.size,
                )
            }
        }
        return true
    }

    fun clearMessage() {
        try {
            clearMessageInternal()
        } catch (failure: Throwable) {
            noteDiagnostic(I18n.s(R.string.s278), failure)
            notifyListeners(structural = true)
        }
    }

    private fun clearMessageInternal() {
        synchronized(lock) {
            message = ""
            error = ""
        }
        notifyListeners(structural = true)
    }
}
