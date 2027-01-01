package app.sinal

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pasta e leitura das gravações locais.
 *
 * Os WAV ficam no armazenamento próprio do app, na pasta de
 * música externa quando ela existe, para a biblioteca listar,
 * ouvir, compartilhar e apagar sem pedir permissão de arquivos.
 * Nada sai do aparelho sem o toque em compartilhar.
 */
object RecordingStore {

    // O6: cache da biblioteca. A lista só relê o disco quando a
    // assinatura da pasta muda, nome, tamanho e mtime dos WAV.
    // A tela pede em segundo plano e mostra o cache na hora.
    @Volatile
    private var cachedList: List<Recording>? = null

    @Volatile
    private var cachedSignature: String = ""

    private val peaksCache = mutableMapOf<String, Pair<Long, List<Float>>>()

    fun invalidateCache() {
        cachedList = null
        cachedSignature = ""
        synchronized(peaksCache) { peaksCache.clear() }
    }

    private fun signature(dirs: List<File>): String {
        val builder = StringBuilder()
        for (dir in dirs) {
            builder.append(dir.absolutePath).append(':')
                .append(dir.lastModified()).append(';')
            val names = dir.list { _, name ->
                name.lowercase().endsWith(".wav")
            } ?: emptyArray()
            for (name in names.sorted()) {
                val file = File(dir, name)
                builder.append(name).append(':').append(file.length())
                    .append(':').append(file.lastModified()).append(',')
            }
        }
        return builder.toString()
    }

    @Volatile
    var lastError: String? = null
        private set

    private fun noteError(stage: String, error: Throwable) {
        lastError = I18n.s(R.string.s001) + stage + ": " +
            error.javaClass.simpleName + ": " +
            (error.message ?: I18n.s(R.string.s002))
    }

    data class Recording(
        val file: File,
        val name: String,
        val modifiedAt: Long,
        val sizeBytes: Long,
        val channels: Int,
        val sampleRate: Int,
        val durationMs: Long,
        // Faixa 0 é gravação simples. Faixas 1 e 2 são os dois
        // WAV separados da mesma sessão, com a mesma chave de
        // sessão para a biblioteca agrupar os dois arquivos.
        val trackNumber: Int = 0,
        val sessionKey: String = "",
    )

    fun directory(ctx: Context): File {
        val external = try {
            ctx.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
        } catch (error: Throwable) {
            noteError(I18n.s(R.string.s701), error)
            null
        }
        val base = if (external != null) {
            File(external, "Riva")
        } else {
            File(ctx.filesDir, "recordings")
        }
        try {
            if (!base.exists()) base.mkdirs()
        } catch (error: Throwable) {
            noteError(I18n.s(R.string.s702), error)
        }
        return base
    }

    fun list(ctx: Context): List<Recording> {
        return try {
            val dir = directory(ctx)
            val oldDir = dir.parentFile?.let { File(it, "Sinal") }
            val dirs = listOfNotNull(
                dir,
                oldDir?.takeIf { it.exists() && it != dir },
            )
            val sig = signature(dirs)
            val cached = cachedList
            if (cached != null && sig == cachedSignature) {
                return cached
            }
            val files = dirs.flatMap { folder ->
                folder.listFiles { file ->
                    file.isFile &&
                        file.name.lowercase().endsWith(".wav")
                }?.toList() ?: emptyList()
            }
            val result = files
                .mapNotNull { parse(it) }
                .sortedByDescending { it.modifiedAt }
            cachedList = result
            cachedSignature = sig
            result
        } catch (error: Throwable) {
            noteError(I18n.s(R.string.s703), error)
            emptyList()
        }
    }

    fun parse(file: File): Recording? {
        if (!file.isFile || file.length() < 44L) return null
        return try {
            val head = ByteArray(44)
            file.inputStream().use { input ->
                var read = 0
                while (read < head.size) {
                    val n = input.read(head, read, head.size - read)
                    if (n < 0) break
                    read += n
                }
                if (read < head.size) return null
            }
            if (String(head, 0, 4, Charsets.US_ASCII) != "RIFF") return null
            if (String(head, 8, 4, Charsets.US_ASCII) != "WAVE") return null
            val buffer = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            val channels = buffer.getShort(22).toInt() and 0xffff
            val sampleRate = buffer.getInt(24)
            val dataBytes = buffer.getInt(40).toLong() and 0xffffffffL
            if (channels <= 0 || sampleRate <= 0) return null
            val frames = dataBytes / (channels * 2L)
            Recording(
                file = file,
                name = file.name,
                modifiedAt = file.lastModified(),
                sizeBytes = file.length(),
                channels = channels,
                sampleRate = sampleRate,
                durationMs = frames * 1000L / sampleRate,
                trackNumber = RustCore.recordingTrack(file.name),
                sessionKey = RustCore.sessionKey(file.name),
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Recupera gravação interrompida por queda do app ou do
     * aparelho: arquivo .part com PCM depois do cabeçalho ganha
     * cabeçalho final pelo tamanho real e entra na biblioteca.
     * Devolve quantas foram recuperadas.
     */
    fun recoverPartials(ctx: Context): Int {
        return try {
            val dir = directory(ctx)
            val oldDir = dir.parentFile?.let { File(it, "Sinal") }
            var total = recoverPartialsInternal(dir)
            if (oldDir != null && oldDir.exists() && oldDir != dir) {
                total += recoverPartialsInternal(oldDir)
            }
            total
        } catch (error: Throwable) {
            noteError(I18n.s(R.string.s282), error)
            0
        }
    }

    private fun recoverPartialsInternal(dir: File): Int {
        val partials = dir.listFiles { file ->
            file.isFile && file.name.lowercase().endsWith(".wav.part")
        } ?: return 0
        var recovered = 0
        for (partial in partials) {
            try {
                if (partial.length() <= 44L) {
                    partial.delete()
                    continue
                }
                val head = ByteArray(44)
                partial.inputStream().use { it.read(head) }
                if (String(head, 0, 4, Charsets.US_ASCII) != "RIFF") continue
                val buffer = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
                val channels = buffer.getShort(22).toInt() and 0xffff
                val sampleRate = buffer.getInt(24)
                if (channels <= 0 || sampleRate <= 0) continue
                val frameBytes = channels * 2L
                var dataBytes = partial.length() - 44L
                dataBytes -= dataBytes % frameBytes
                // Arquivo só com cabeçalho ou com menos de um
                // décimo de segundo não é gravação útil. Ele é
                // descartado em vez de aparecer na biblioteca
                // como recuperação de 0 segundos.
                val minUsefulBytes = sampleRate.toLong() * frameBytes / 10L
                if (dataBytes < minUsefulBytes) {
                    partial.delete()
                    continue
                }
                val header = RustCore.wavHeader(channels, sampleRate, dataBytes)
                    ?: continue
                RandomAccessFile(partial, "rw").use { raf ->
                    raf.setLength(44L + dataBytes)
                    raf.seek(0L)
                    raf.write(header)
                }
                val targetName = partial.name.removeSuffix(".part")
                var target = File(dir, targetName)
                var suffix = 2
                while (target.exists()) {
                    val base = targetName.removeSuffix(".wav")
                    val renamed = if (RustCore.recordingTrack(targetName) > 0) {
                        base.dropLast("-faixa1".length) + "-" + suffix +
                            base.takeLast("-faixa1".length) + ".wav"
                    } else {
                        base + "-" + suffix + ".wav"
                    }
                    target = File(dir, renamed)
                    suffix += 1
                }
                if (partial.renameTo(target)) recovered += 1
            } catch (_: Exception) {
                // Arquivo ilegível fica onde está, sem apagar dado
                // de quem usa por uma falha de leitura nossa.
            }
        }
        return recovered
    }

    /** Picos da onda guardados ao lado do WAV, um byte por
     * quarto de segundo, 0 a 255. Gravação antiga sem o
     * arquivo devolve lista vazia e a biblioteca mostra o
     * estado simples, sem quebrar. */
    fun peaksFile(file: File): File =
        File(file.parentFile, file.name + ".peaks")

    fun writePeaks(file: File, peaks: List<Float>) {
        val bytes = ByteArray(peaks.size) { index ->
            (peaks[index].coerceIn(0f, 1f) * 255f).toInt().toByte()
        }
        peaksFile(file).writeBytes(bytes)
    }

    fun readPeaks(file: File): List<Float> {
        return try {
            val sidecar = peaksFile(file)
            if (!sidecar.isFile) return emptyList()
            val stamp = sidecar.lastModified() * 31L + sidecar.length()
            synchronized(peaksCache) {
                peaksCache[file.absolutePath]?.let { (cachedStamp, peaks) ->
                    if (cachedStamp == stamp) return peaks
                }
            }
            val peaks = sidecar.readBytes()
                .map { (it.toInt() and 0xff) / 255f }
            synchronized(peaksCache) {
                peaksCache[file.absolutePath] = stamp to peaks
            }
            peaks
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** Marcadores fora do WAV: arquivo lateral versionado com
     * os instantes em ms. Sobrevive a fechar o app e nunca
     * toca nos bytes do WAV. */
    fun markersFile(file: File): File =
        File(file.parentFile, file.name + ".marcadores.json")

    fun writeMarkers(file: File, markersMs: List<Long>) {
        val body = "{\"versao\":1,\"marcadores_ms\":[" +
            markersMs.joinToString(",") + "]}"
        markersFile(file).writeText(body)
    }

    fun readMarkers(file: File): List<Long> {
        return try {
            val sidecar = markersFile(file)
            if (!sidecar.isFile) return emptyList()
            Regex("-?\\d+").findAll(sidecar.readText())
                .map { it.value.toLong() }
                .filter { it >= 0L }
                .drop(1)
                .toList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /**
     * Cópia alinhada da faixa: deslocamento positivo põe
     * silêncio no começo, negativo apara o começo, sempre em
     * quadros inteiros. Original intacto, cópia nova na mesma
     * pasta com nome claro, picos e marcadores deslocados
     * junto quando existem.
     */
    fun exportAligned(recording: Recording, offsetMs: Long): File? {
        return try {
            val source = recording.file
            val frameBytes = recording.channels * 2
            if (frameBytes <= 0 || recording.sampleRate <= 0) return null
            val shiftFrames = Math.round(
                offsetMs.toDouble() * recording.sampleRate / 1000.0,
            )
            val data = source.readBytes()
            if (data.size < 44) return null
            val pcm = data.copyOfRange(44, data.size)
            val usable = pcm.size - pcm.size % frameBytes
            val shifted: ByteArray = when {
                shiftFrames > 0L -> {
                    val silence = ByteArray(
                        (shiftFrames * frameBytes).toInt(),
                    )
                    silence + pcm.copyOf(usable)
                }
                shiftFrames < 0L -> {
                    val drop = (-shiftFrames * frameBytes).toInt()
                        .coerceAtMost(usable)
                    pcm.copyOfRange(drop, usable)
                }
                else -> pcm.copyOf(usable)
            }
            if (shifted.isEmpty()) return null
            val header = RustCore.wavHeader(
                recording.channels,
                recording.sampleRate,
                shifted.size.toLong(),
            ) ?: return null
            val base = source.name.removeSuffix(".wav")
            val sign = if (offsetMs >= 0L) "+" else ""
            var target = File(
                source.parentFile,
                base + "-alinhada" + sign + offsetMs + "ms.wav",
            )
            var suffix = 2
            while (target.exists()) {
                target = File(
                    source.parentFile,
                    base + "-alinhada" + sign + offsetMs + "ms-" +
                        suffix + ".wav",
                )
                suffix += 1
            }
            target.outputStream().use { output ->
                output.write(header)
                output.write(shifted)
            }
            try {
                val peaks = readPeaks(source)
                if (peaks.isNotEmpty()) {
                    val buckets = (offsetMs / 250L).toInt()
                    val moved = when {
                        buckets > 0 -> List(buckets) { 0f } + peaks
                        buckets < 0 -> peaks.drop(-buckets)
                        else -> peaks
                    }
                    if (moved.isNotEmpty()) writePeaks(target, moved)
                }
                val markers = readMarkers(source)
                    .map { it + offsetMs }
                    .filter { it >= 0L }
                if (markers.isNotEmpty()) writeMarkers(target, markers)
            } catch (_: Throwable) {
            }
            invalidateCache()
            target
        } catch (error: Throwable) {
            noteError(I18n.s(R.string.riva_align_title), error)
            null
        }
    }

    fun deleteWithPeaks(file: File): Boolean {
        try {
            peaksFile(file).delete()
            markersFile(file).delete()
        } catch (_: Throwable) {
        }
        val deleted = file.delete()
        if (deleted) invalidateCache()
        return deleted
    }

    fun shareUriName(file: File): String = "recordings/" + file.name
}
