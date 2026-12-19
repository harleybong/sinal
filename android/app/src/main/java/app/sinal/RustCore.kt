package app.sinal

/**
 * Ponte JNI com o núcleo Rust, mesmo padrão dos outros apps.
 * O núcleo cuida do cabeçalho WAV, do medidor em dBFS, do plano
 * de compensação de atraso, dos nomes de sessão com duas
 * faixas separadas, da mistura só do retorno e da comparação
 * de versões. Ganho e mistura valem só para a cópia ouvida no
 * retorno, nunca para o PCM gravado.
 */
object RustCore {

    @Volatile
    var loadError: String? = null
        private set

    @Volatile
    var available: Boolean = try {
        System.loadLibrary("sinal")
        true
    } catch (error: Throwable) {
        loadError = "Etapa carregar núcleo Rust: " +
            error.javaClass.simpleName + ": " +
            (error.message ?: "sem mensagem")
        false
    }
        private set

    private fun noteNativeFailure(stage: String, error: Throwable) {
        available = false
        loadError = "Etapa " + stage + ": " +
            error.javaClass.simpleName + ": " +
            (error.message ?: "sem mensagem")
    }

    @JvmStatic
    external fun nativeVersion(): String?

    @JvmStatic
    external fun nativeWavHeader(
        channels: Int,
        sampleRate: Int,
        dataBytes: Long,
    ): ByteArray?

    @JvmStatic
    external fun nativeAnalyze(pcm: ByteArray, length: Int): DoubleArray?

    @JvmStatic
    external fun nativeCompensation(delayMs: Long, sampleRate: Int): LongArray?

    @JvmStatic
    external fun nativeApplyGain(
        pcm: ByteArray,
        length: Int,
        gainPermille: Int,
    ): ByteArray?

    @JvmStatic
    external fun nativeMedianLatency(samples: DoubleArray): Double

    @JvmStatic
    external fun nativeCompareVersions(a: String, b: String): Int

    @JvmStatic
    external fun nativeValidRecordingName(name: String): Boolean

    @JvmStatic
    external fun nativeSessionFileName(
        stamp: String,
        collisionSuffix: Int,
        track: Int,
    ): String?

    @JvmStatic
    external fun nativeSessionKey(name: String): String?

    @JvmStatic
    external fun nativeRecordingTrack(name: String): Int

    @JvmStatic
    external fun nativeMixReturn(
        first: ByteArray,
        firstLength: Int,
        firstChannels: Int,
        second: ByteArray,
        secondLength: Int,
        secondChannels: Int,
        gainPermille: Int,
    ): ByteArray?

    fun version(): String {
        if (!available) return "indisponível"
        return try {
            nativeVersion() ?: "?"
        } catch (error: Throwable) {
            noteNativeFailure("ler versão do núcleo Rust", error)
            "indisponível"
        }
    }

    fun wavHeader(channels: Int, sampleRate: Int, dataBytes: Long): ByteArray? {
        if (!available) return null
        return try {
            nativeWavHeader(channels, sampleRate, dataBytes)
        } catch (error: Throwable) {
            noteNativeFailure("montar cabeçalho WAV no núcleo Rust", error)
            null
        }
    }

    data class Level(
        val peakDb: Double,
        val rmsDb: Double,
        val clippingSamples: Int,
        val peakLinear: Double,
    )

    fun analyze(pcm: ByteArray, length: Int): Level {
        val out = if (!available) {
            null
        } else {
            try {
                nativeAnalyze(pcm, length)
            } catch (error: Throwable) {
                noteNativeFailure("medir nível no núcleo Rust", error)
                null
            }
        }
        if (out == null || out.size < 4) {
            return Level(-120.0, -120.0, 0, 0.0)
        }
        return Level(out[0], out[1], out[2].toInt(), out[3])
    }

    /** Par aparar e preencher, em quadros. */
    fun compensation(delayMs: Long, sampleRate: Int): Pair<Long, Long> {
        val out = if (!available) {
            null
        } else {
            try {
                nativeCompensation(delayMs, sampleRate)
            } catch (error: Throwable) {
                noteNativeFailure("calcular compensação no núcleo Rust", error)
                null
            }
        }
        if (out == null || out.size < 2) return 0L to 0L
        return out[0] to out[1]
    }

    /**
     * Cópia do PCM com ganho para o retorno de áudio. O bloco
     * original, que vai para o WAV e para o medidor, não muda.
     */
    fun applyGain(pcm: ByteArray, length: Int, volumePercent: Int): ByteArray {
        if (!available) return pcm.copyOf(length)
        return try {
            nativeApplyGain(pcm, length, volumePercent * 10)
                ?: pcm.copyOf(length)
        } catch (error: Throwable) {
            noteNativeFailure("aplicar ganho do retorno no núcleo Rust", error)
            pcm.copyOf(length)
        }
    }

    fun medianLatency(samples: List<Double>): Double? {
        if (!available || samples.isEmpty()) return null
        return try {
            val value = nativeMedianLatency(samples.toDoubleArray())
            if (value >= 0.0) value else null
        } catch (error: Throwable) {
            noteNativeFailure("calcular mediana no núcleo Rust", error)
            null
        }
    }

    fun isNewer(current: String, latest: String): Boolean {
        if (!available) return false
        return try {
            nativeCompareVersions(current, latest) < 0
        } catch (error: Throwable) {
            noteNativeFailure("comparar versões no núcleo Rust", error)
            false
        }
    }

    fun validRecordingName(name: String): Boolean {
        if (!available) return false
        return try {
            nativeValidRecordingName(name)
        } catch (error: Throwable) {
            noteNativeFailure("validar nome no núcleo Rust", error)
            false
        }
    }

    /**
     * Nome do arquivo da faixa. Faixa 0 é a gravação simples,
     * faixas 1 e 2 são os dois WAV separados da mesma sessão.
     * Sem núcleo, o mesmo padrão é montado aqui para a gravação
     * não depender de um nome chutado em outro lugar.
     */
    fun sessionFileName(stamp: String, collisionSuffix: Int, track: Int): String? {
        if (available) {
            try {
                return nativeSessionFileName(stamp, collisionSuffix, track)
            } catch (error: Throwable) {
                noteNativeFailure("montar nome da sessão no núcleo Rust", error)
            }
        }
        if (!stamp.matches(Regex("\\d{8}-\\d{6}")) ||
            collisionSuffix == 1 || track !in 0..2
        ) {
            return null
        }
        val suffix = if (collisionSuffix > 1) "-$collisionSuffix" else ""
        val trackPart = if (track > 0) "-faixa$track" else ""
        return "sinal-$stamp$suffix$trackPart.wav"
    }

    fun recordingTrack(name: String): Int {
        if (available) {
            try {
                return nativeRecordingTrack(name)
            } catch (error: Throwable) {
                noteNativeFailure("ler faixa do nome no núcleo Rust", error)
            }
        }
        val lower = name.lowercase()
        return when {
            lower.endsWith("-faixa1.wav") -> 1
            lower.endsWith("-faixa2.wav") -> 2
            else -> 0
        }
    }

    /** Chave que agrupa as duas faixas da mesma sessão. */
    fun sessionKey(name: String): String {
        if (available) {
            try {
                nativeSessionKey(name)?.let { return it }
            } catch (error: Throwable) {
                noteNativeFailure("agrupar sessão no núcleo Rust", error)
            }
        }
        val base = name.removeSuffix(".wav").removeSuffix(".WAV")
        return if (recordingTrack(name) > 0) {
            base.dropLast("-faixa1".length)
        } else {
            base
        }
    }

    /**
     * Mistura das duas faixas só para ouvir no retorno, em
     * estéreo e com saturação segura no Rust. Os blocos
     * originais, que vão para os dois WAV, não mudam.
     */
    fun mixReturn(
        first: ByteArray,
        firstLength: Int,
        firstChannels: Int,
        second: ByteArray,
        secondLength: Int,
        secondChannels: Int,
        volumePercent: Int,
    ): ByteArray {
        if (!available) return ByteArray(0)
        return try {
            nativeMixReturn(
                first,
                firstLength,
                firstChannels,
                second,
                secondLength,
                secondChannels,
                volumePercent * 10,
            ) ?: ByteArray(0)
        } catch (error: Throwable) {
            noteNativeFailure("misturar retorno no núcleo Rust", error)
            ByteArray(0)
        }
    }
}
