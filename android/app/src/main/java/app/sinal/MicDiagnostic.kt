package app.sinal

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.MicrophoneInfo
import android.os.Build
import java.util.Locale
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Diagnóstico dos microfones internos, só leitura do que o
 * Android declara mais uma captura curta de medição sem
 * arquivo. Não promete cápsula isolada: direção frontal ou
 * traseira aqui é a direção lógica da plataforma, e quem
 * escolhe a cápsula continua sendo o sistema.
 */
object MicDiagnostic {

    const val DIRECTION_AUTO = 0
    const val DIRECTION_FRONT = 1
    const val DIRECTION_REAR = 2

    interface Listener {
        fun onLevel(direction: Int, peakDb: Double, rmsDb: Double, active: String)
        fun onError(direction: Int, message: String)
    }

    @Volatile
    private var running = false
    private var thread: Thread? = null
    private var record: AudioRecord? = null

    val isRunning: Boolean
        get() = running

    private fun unknown(): String = I18n.s(R.string.micdiag_unknown)

    private fun valueOrUnknown(value: String?): String =
        value?.takeIf { it.isNotBlank() } ?: unknown()

    private fun floatOrUnknown(value: Float): String =
        if (value.isNaN() || value.isInfinite()) {
            unknown()
        } else {
            String.format(Locale.US, "%.4f", value)
        }

    private fun locationLabel(location: Int): String = when (location) {
        MicrophoneInfo.LOCATION_MAINBODY -> I18n.s(R.string.micdiag_loc_mainbody)
        MicrophoneInfo.LOCATION_MAINBODY_MOVABLE ->
            I18n.s(R.string.micdiag_loc_movable)
        MicrophoneInfo.LOCATION_PERIPHERAL ->
            I18n.s(R.string.micdiag_loc_peripheral)
        else -> unknown()
    }

    private fun directionalityLabel(value: Int): String = when (value) {
        MicrophoneInfo.DIRECTIONALITY_OMNI -> I18n.s(R.string.micdiag_dir_omni)
        MicrophoneInfo.DIRECTIONALITY_BI_DIRECTIONAL ->
            I18n.s(R.string.micdiag_dir_bi)
        MicrophoneInfo.DIRECTIONALITY_CARDIOID ->
            I18n.s(R.string.micdiag_dir_cardioid)
        MicrophoneInfo.DIRECTIONALITY_HYPER_CARDIOID ->
            I18n.s(R.string.micdiag_dir_hyper)
        MicrophoneInfo.DIRECTIONALITY_SUPER_CARDIOID ->
            I18n.s(R.string.micdiag_dir_super)
        else -> unknown()
    }

    private fun coordinateLabel(
        coordinate: MicrophoneInfo.Coordinate3F?,
    ): String {
        if (coordinate == null) return unknown()
        return "x=" + floatOrUnknown(coordinate.x) +
            ", y=" + floatOrUnknown(coordinate.y) +
            ", z=" + floatOrUnknown(coordinate.z)
    }

    private fun channelMappingLabel(info: MicrophoneInfo): String {
        val mapping = try {
            info.channelMapping
        } catch (error: Throwable) {
            null
        }
        if (mapping.isNullOrEmpty()) return unknown()
        return mapping.joinToString("; ") { pair ->
            val kind = when (pair.second) {
                MicrophoneInfo.CHANNEL_MAPPING_DIRECT ->
                    I18n.s(R.string.micdiag_channel_direct)
                MicrophoneInfo.CHANNEL_MAPPING_PROCESSED ->
                    I18n.s(R.string.micdiag_channel_processed)
                else -> unknown()
            }
            I18n.s(R.string.micdiag_channel) + " " + pair.first + ": " + kind
        }
    }

    private fun microphoneLines(info: MicrophoneInfo, index: Int): List<String> {
        val lines = mutableListOf<String>()
        lines.add(I18n.s(R.string.micdiag_mic) + " " + (index + 1) + ":")
        lines.add(
            "  " + I18n.s(R.string.micdiag_description) + ": " +
                valueOrUnknown(info.description),
        )
        lines.add("  id: " + info.id)
        lines.add(
            "  " + I18n.s(R.string.micdiag_type) + ": " + info.type,
        )
        lines.add(
            "  " + I18n.s(R.string.micdiag_address) + ": " +
                valueOrUnknown(info.address),
        )
        lines.add(
            "  " + I18n.s(R.string.micdiag_location) + ": " +
                locationLabel(info.location),
        )
        lines.add(
            "  " + I18n.s(R.string.micdiag_group) + ": " +
                if (info.group == MicrophoneInfo.GROUP_UNKNOWN) {
                    unknown()
                } else {
                    info.group.toString()
                },
        )
        lines.add(
            "  " + I18n.s(R.string.micdiag_index_group) + ": " +
                info.indexInTheGroup,
        )
        lines.add(
            "  " + I18n.s(R.string.micdiag_position) + ": " +
                coordinateLabel(info.position),
        )
        lines.add(
            "  " + I18n.s(R.string.micdiag_orientation) + ": " +
                coordinateLabel(info.orientation),
        )
        lines.add(
            "  " + I18n.s(R.string.micdiag_directionality) + ": " +
                directionalityLabel(info.directionality),
        )
        lines.add(
            "  " + I18n.s(R.string.micdiag_sensitivity) + ": " +
                floatOrUnknown(info.sensitivity),
        )
        lines.add(
            "  " + I18n.s(R.string.micdiag_max_spl) + ": " +
                floatOrUnknown(info.maxSpl),
        )
        lines.add(
            "  " + I18n.s(R.string.micdiag_min_spl) + ": " +
                floatOrUnknown(info.minSpl),
        )
        lines.add(
            "  " + I18n.s(R.string.micdiag_channel_mapping) + ": " +
                channelMappingLabel(info),
        )
        return lines
    }

    /** Texto completo do diagnóstico parado, sem gravar nada. */
    fun snapshot(context: Context): String {
        val lines = mutableListOf<String>()
        lines.add(I18n.s(R.string.micdiag_snapshot_title))
        lines.add(I18n.s(R.string.micdiag_snapshot_note))
        lines.add(
            I18n.s(R.string.micdiag_android_api) + ": " + Build.VERSION.SDK_INT,
        )
        val manager = context.getSystemService(Context.AUDIO_SERVICE)
            as? AudioManager
        if (manager == null) {
            lines.add(I18n.s(R.string.micdiag_no_audio_manager))
            return lines.joinToString("\n")
        }
        lines.add("")
        lines.add(I18n.s(R.string.micdiag_builtin_devices))
        val devices = try {
            manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        } catch (error: Throwable) {
            lines.add(
                I18n.s(R.string.micdiag_read_error) + ": " +
                    (error.message ?: error.javaClass.simpleName),
            )
            emptyList()
        }
        if (devices.isEmpty()) {
            lines.add(I18n.s(R.string.micdiag_none_declared))
        }
        for ((index, device) in devices.withIndex()) {
            lines.add(
                I18n.s(R.string.micdiag_device) + " " + (index + 1) + ":",
            )
            lines.add("  id: " + device.id)
            lines.add(
                "  " + I18n.s(R.string.micdiag_name) + ": " +
                    valueOrUnknown(device.productName?.toString()),
            )
            lines.add(
                "  " + I18n.s(R.string.micdiag_address) + ": " +
                    if (Build.VERSION.SDK_INT >= 28) {
                        valueOrUnknown(device.address)
                    } else {
                        unknown()
                    },
            )
            lines.add(
                "  " + I18n.s(R.string.micdiag_channels) + ": " +
                    device.channelCounts.joinToString(", ")
                        .ifBlank { unknown() },
            )
            lines.add(
                "  " + I18n.s(R.string.micdiag_sample_rates) + ": " +
                    device.sampleRates.joinToString(", ")
                        .ifBlank { unknown() },
            )
        }
        lines.add("")
        lines.add(I18n.s(R.string.micdiag_declared_mics))
        if (Build.VERSION.SDK_INT < 28) {
            lines.add(I18n.s(R.string.micdiag_needs_api28))
            return lines.joinToString("\n")
        }
        val microphones = try {
            manager.microphones
        } catch (error: Throwable) {
            lines.add(
                I18n.s(R.string.micdiag_read_error) + ": " +
                    (error.message ?: error.javaClass.simpleName),
            )
            emptyList()
        }
        if (microphones.isEmpty()) {
            lines.add(I18n.s(R.string.micdiag_none_declared))
        }
        for ((index, info) in microphones.withIndex()) {
            lines.addAll(microphoneLines(info, index))
        }
        return lines.joinToString("\n")
    }

    private fun activeLines(capture: AudioRecord): String {
        if (Build.VERSION.SDK_INT < 28) {
            return I18n.s(R.string.micdiag_needs_api28)
        }
        val active = try {
            capture.activeMicrophones
        } catch (error: Throwable) {
            return I18n.s(R.string.micdiag_read_error) + ": " +
                (error.message ?: error.javaClass.simpleName)
        }
        val lines = mutableListOf<String>()
        lines.add(I18n.s(R.string.micdiag_active_mics))
        if (active.isEmpty()) {
            lines.add(I18n.s(R.string.micdiag_none_declared))
        }
        for ((index, info) in active.withIndex()) {
            lines.addAll(microphoneLines(info, index))
        }
        val routed = try {
            capture.routedDevice
        } catch (error: Throwable) {
            null
        }
        lines.add(
            I18n.s(R.string.micdiag_routed) + ": " +
                if (routed == null) {
                    unknown()
                } else {
                    valueOrUnknown(routed.productName?.toString()) +
                        " (id " + routed.id + ", " +
                        I18n.s(R.string.micdiag_type) + " " + routed.type + ")"
                },
        )
        return lines.joinToString("\n")
    }

    /**
     * Captura curta de medição, sem arquivo. Devolve erro
     * legível ou null se começou. Direção lógica exige
     * Android 10 em diante.
     */
    fun startTest(
        context: Context,
        direction: Int,
        listener: Listener,
    ): String? {
        stopTest()
        if (Build.VERSION.SDK_INT < 29) {
            return I18n.s(R.string.micdiag_needs_api29)
        }
        val manager = context.getSystemService(Context.AUDIO_SERVICE)
            as? AudioManager
            ?: return I18n.s(R.string.micdiag_no_audio_manager)
        val source = if (
            manager.getProperty(
                AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED,
            ) == "true"
        ) {
            MediaRecorder.AudioSource.UNPROCESSED
        } else {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
        val sampleRate = 44100
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) return I18n.s(R.string.micdiag_buffer_error)
        val capture = try {
            AudioRecord.Builder()
                .setAudioSource(source)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minBuffer, sampleRate))
                .build()
        } catch (error: Throwable) {
            return I18n.s(R.string.micdiag_start_error) + ": " +
                (error.message ?: error.javaClass.simpleName)
        }
        if (capture.state != AudioRecord.STATE_INITIALIZED) {
            capture.release()
            return I18n.s(R.string.micdiag_start_error)
        }
        try {
            val builtin = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            if (builtin != null) capture.preferredDevice = builtin
            val logical = when (direction) {
                DIRECTION_FRONT -> AudioRecord.MIC_DIRECTION_TOWARDS_USER
                DIRECTION_REAR -> AudioRecord.MIC_DIRECTION_AWAY_FROM_USER
                else -> AudioRecord.MIC_DIRECTION_UNSPECIFIED
            }
            capture.setPreferredMicrophoneDirection(logical)
            capture.startRecording()
        } catch (error: Throwable) {
            capture.release()
            return I18n.s(R.string.micdiag_start_error) + ": " +
                (error.message ?: error.javaClass.simpleName)
        }
        if (capture.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            capture.release()
            return I18n.s(R.string.micdiag_start_error)
        }
        record = capture
        running = true
        val worker = Thread({
            val buffer = ShortArray(2048)
            var lastReport = 0L
            try {
                while (running) {
                    val read = capture.read(buffer, 0, buffer.size)
                    if (read < 0) {
                        if (running) {
                            listener.onError(
                                direction,
                                I18n.s(R.string.micdiag_read_capture_error) +
                                    " (" + read + ")",
                            )
                        }
                        break
                    }
                    if (read == 0) continue
                    var peak = 0.0
                    var sumSquares = 0.0
                    for (i in 0 until read) {
                        val sample = buffer[i].toDouble() / 32768.0
                        val magnitude = kotlin.math.abs(sample)
                        if (magnitude > peak) peak = magnitude
                        sumSquares += sample * sample
                    }
                    val rms = sqrt(sumSquares / read)
                    val now = System.currentTimeMillis()
                    if (now - lastReport >= 200L) {
                        lastReport = now
                        listener.onLevel(
                            direction,
                            if (peak > 0.0) 20.0 * log10(peak) else -120.0,
                            if (rms > 0.0) 20.0 * log10(rms) else -120.0,
                            activeLines(capture),
                        )
                    }
                }
            } catch (error: Throwable) {
                if (running) {
                    listener.onError(
                        direction,
                        I18n.s(R.string.micdiag_read_capture_error) + ": " +
                            (error.message ?: error.javaClass.simpleName),
                    )
                }
            } finally {
                running = false
            }
        }, "sinal-diagnostico-microfone")
        thread = worker
        worker.start()
        return null
    }

    fun stopTest() {
        running = false
        val capture = record
        record = null
        if (capture != null) {
            try {
                if (capture.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    capture.stop()
                }
            } catch (error: Throwable) {
                // Parar o diagnóstico nunca derruba a tela.
            }
            try {
                capture.release()
            } catch (error: Throwable) {
                // Idem.
            }
        }
        thread = null
    }
}
