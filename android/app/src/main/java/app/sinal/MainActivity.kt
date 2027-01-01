package app.sinal

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Riva, gravador seco por USB.
 *
 * A tela segue a prévia v4 aprovada como especificação
 * idêntica: fundo limpo, respiro, vermelho do gravar,
 * tipografia grande, cartões leves, medidor simples com pico
 * e RMS, onda real rolando e botão circular de gravar. Guia
 * e retorno em aba própria. Em janela larga, a partir de
 * 600dp, trilho lateral e duas colunas. No celular a barra
 * inferior é inteligente: parado mostra gravar, biblioteca
 * e ajustes, gravando vira controle da gravação.
 *
 * Temas claro, escuro e preto OLED nos Ajustes, padrão
 * escuro como na prévia. Voltar navega dentro do app e só
 * fecha no fim da pilha. Sem barra preta no topo.
 */
class MainActivity : Activity(), AudioEngine.Listener {

    private enum class ThemeMode { CLARO, ESCURO, OLED }

    private data class Palette(
        val bgTop: Int,
        val bgMid: Int,
        val bgBottom: Int,
        val card: Int,
        val cardStroke: Int,
        val text: Int,
        val subText: Int,
        val muted: Int,
        val navInactive: Int,
        val navBg: Int,
        val inputBg: Int,
        val accent: Int,
        val accentSoft: Int,
        val track: Int,
        val good: Int,
        val wave: Int,
        val lightBars: Boolean,
    )

    private var themeMode = ThemeMode.ESCURO
    private val red get() = palette.accent
    private val redDark get() = palette.accent

    // O1: paleta calculada uma vez por tema e reaproveitada.
    // Antes cada acesso construía Palette nova com parseColor.
    private val palettes: Map<ThemeMode, Palette> by lazy {
        ThemeMode.values().associateWith { mode ->
            when (mode) {
            ThemeMode.CLARO -> Palette(
                bgTop = Color.parseColor("#F6F6F4"),
                bgMid = Color.parseColor("#F6F6F4"),
                bgBottom = Color.parseColor("#F6F6F4"),
                card = Color.WHITE,
                cardStroke = Color.parseColor("#E7E7E2"),
                text = Color.parseColor("#1C1D1F"),
                subText = Color.parseColor("#74767A"),
                muted = Color.parseColor("#74767A"),
                navInactive = Color.parseColor("#74767A"),
                navBg = Color.WHITE,
                inputBg = Color.parseColor("#ECECEA"),
                accent = Color.parseColor("#D93A3E"),
                accentSoft = Color.parseColor("#FDECEC"),
                track = Color.parseColor("#ECECEA"),
                good = Color.parseColor("#2E9E6B"),
                wave = Color.parseColor("#C9C9C4"),
                lightBars = true,
            )
            ThemeMode.ESCURO -> Palette(
                bgTop = Color.parseColor("#17181A"),
                bgMid = Color.parseColor("#17181A"),
                bgBottom = Color.parseColor("#17181A"),
                card = Color.parseColor("#202124"),
                cardStroke = Color.parseColor("#2E2F33"),
                text = Color.parseColor("#F2F2F0"),
                subText = Color.parseColor("#A3A5AA"),
                muted = Color.parseColor("#A3A5AA"),
                navInactive = Color.parseColor("#A3A5AA"),
                navBg = Color.parseColor("#202124"),
                inputBg = Color.parseColor("#2C2D30"),
                accent = Color.parseColor("#F0565A"),
                accentSoft = Color.parseColor("#3A2224"),
                track = Color.parseColor("#2C2D30"),
                good = Color.parseColor("#4CC38A"),
                wave = Color.parseColor("#4A4B4F"),
                lightBars = false,
            )
            ThemeMode.OLED -> Palette(
                bgTop = Color.BLACK,
                bgMid = Color.BLACK,
                bgBottom = Color.BLACK,
                card = Color.parseColor("#0A0A0A"),
                cardStroke = Color.parseColor("#262626"),
                text = Color.parseColor("#F5F5F5"),
                subText = Color.parseColor("#B8B8B8"),
                muted = Color.parseColor("#B8B8B8"),
                navInactive = Color.parseColor("#B8B8B8"),
                navBg = Color.parseColor("#0A0A0A"),
                inputBg = Color.parseColor("#1E1E1E"),
                accent = Color.parseColor("#FF5A5E"),
                accentSoft = Color.parseColor("#2A1113"),
                track = Color.parseColor("#1E1E1E"),
                good = Color.parseColor("#4CC38A"),
                wave = Color.parseColor("#3D3D3D"),
                lightBars = false,
            )
            }
        }
    }

    private val palette: Palette get() = palettes.getValue(themeMode)

    private var tab = ""
    private val tabHistory = mutableListOf<String>()
    private var engineState = AudioEngine.State()
    private var calibrationOpen = false
    private var recoveredCount = 0
    private val startupIssues = mutableListOf<String>()
    private var bootScheduled = false
    private var engineReady = false
    private var activityDestroyed = false
    private var traceRenderMarked = false
    private var traceDynamicMarked = false
    private var returnStatusText: TextView? = null
    private var guideStatusText: TextView? = null
    private var guidePositionText: TextView? = null

    private var compensationEnabled = true
    private var manualAdjustmentMs = 0

    private var player: MediaPlayer? = null
    private var playerPath: String = ""
    private var playerPlaying = false
    private val playerHandler = Handler(Looper.getMainLooper())
    private var playerSeek: SeekBar? = null
    private var playerTime: TextView? = null
    private var playerButton: TextView? = null

    private var meterView: MeterView? = null
    private var peakText: TextView? = null
    private var rmsText: TextView? = null
    private var meterView2: MeterView? = null
    private var peakText2: TextView? = null
    private var rmsText2: TextView? = null
    private var timerText: TextView? = null
    private var sizeText: TextView? = null
    private var statusPill: TextView? = null
    private var waveView1: WaveView? = null
    private var waveView2: WaveView? = null
    private var smartTimerText: TextView? = null
    private var animateTab = false
    private var lastNavRecording: Boolean? = null
    private var lastNavGuideVisible: Boolean? = null
    private var activityResumed = false
    private var libraryRecordings: List<RecordingStore.Recording>? = null
    private var libraryLoading = false
    private val alignOffsets = mutableMapOf<String, Long>()
    private var updateGeneration = 0
    private val libraryWaves = mutableMapOf<String, WaveView>()
    private val deleteArmed = mutableSetOf<String>()

    private var scrollView: ScrollView? = null
    private val scrollPositions = mutableMapOf<String, Int>()
    private var floatingNav: View? = null
    private var railView: View? = null
    private var railPadding: ((Int, Int, Int) -> Unit)? = null

    private var micSnapshot = ""
    private var micTestDirection: Int? = null
    private var micTestStatus = ""
    private var micTestActive = ""
    private var micPendingDirection: Int? = null
    private var micLevelText: TextView? = null
    private var micActiveText: TextView? = null

    private var updateRelease: UpdateChecker.Release? = null
    private var updateStatus = ""
    private var updateChecking = false
    private var updateDownloading = false
    private var updateProgress: Int? = null
    private var updateProgressBar: ProgressBar? = null
    private var updateStatusText: TextView? = null
    private var pendingInstallFile: File? = null

    private val reqAudioPerms = 51
    private val reqGuideDocument = 52

    private val prefs
        get() = getSharedPreferences("sinal", MODE_PRIVATE)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(I18n.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        I18n.init(this)
        RecordingTrace.install(this)
        runBootStage(I18n.s(R.string.s280)) {
            themeMode = when (prefs.getString("tema", "escuro")) {
                "claro" -> ThemeMode.CLARO
                "oled" -> ThemeMode.OLED
                else -> ThemeMode.ESCURO
            }
            compensationEnabled = prefs.getBoolean("compensacao_ligada", true)
            manualAdjustmentMs = prefs.getInt("ajuste_manual_ms", 0)
            if (savedInstanceState != null) {
                tab = savedInstanceState.getString("aba", "rec")
                    ?: "rec"
                if (tab !in listOf("rec", "guide", "lib", "set")) {
                    tab = "rec"
                }
                calibrationOpen =
                    savedInstanceState.getBoolean("calibracao_aberta", false)
                playerPath = savedInstanceState.getString("reproduzindo", "") ?: ""
            }
        }
        if (tab.isBlank()) tab = "rec"
        // Primeira tela antes de qualquer trabalho arriscado. Áudio,
        // arquivos e rede só entram depois do primeiro quadro, cada
        // etapa com erro próprio visível na tela.
        render()
        scheduleBoot()
    }

    private fun recordStartupIssue(stage: String, error: Throwable) {
        val detail = error.message?.takeIf { it.isNotBlank() }
            ?: error.javaClass.simpleName
        val line = I18n.s(R.string.s001) + stage + ": " + error.javaClass.simpleName +
            ": " + detail
        if (!startupIssues.contains(line)) startupIssues.add(line)
        Log.e("Riva", line, error)
    }

    private fun runBootStage(stage: String, block: () -> Unit) {
        try {
            block()
        } catch (error: Throwable) {
            recordStartupIssue(stage, error)
        }
    }

    /** Nenhum toque derruba o app: falha vira diagnóstico visível. */
    private fun safeAction(stage: String, action: () -> Unit) {
        try {
            action()
        } catch (error: Throwable) {
            recordStartupIssue(stage, error)
            render()
        }
    }

    private fun scheduleBoot() {
        if (bootScheduled) return
        bootScheduled = true
        findViewById<View>(android.R.id.content).post {
            if (activityDestroyed || isFinishing) return@post
            bootAfterFirstFrame()
        }
    }

    private fun bootAfterFirstFrame() {
        Thread({
            runBootStage(I18n.s(R.string.s281)) {
                AudioEngine.init(applicationContext)
            }
            runBootStage(I18n.s(R.string.s282)) {
                recoveredCount = RecordingStore.recoverPartials(applicationContext)
            }
            runOnUiThread {
                if (activityDestroyed || isFinishing) return@runOnUiThread
                engineReady = true
                runBootStage(I18n.s(R.string.s283)) {
                    AudioEngine.addListener(this)
                }
                render()
                if (recoveredCount > 0) {
                    Toast.makeText(
                        this,
                        if (recoveredCount == 1) {
                            I18n.s(R.string.s284)
                        } else {
                            I18n.s(R.string.s285, recoveredCount) +
                                I18n.s(R.string.s286)
                        },
                        Toast.LENGTH_LONG,
                    ).show()
                }
                // A3: abertura que já nasceu em segundo plano não
                // sobe monitor, retorno nem atualização. Quando a
                // tela voltar ao primeiro plano, onResume faz isso.
                if (activityResumed) {
                    AudioEngine.setForegroundListener(true)
                    if (tab == "rec" && hasRecordPermission()) {
                        runBootStage(I18n.s(R.string.s143)) {
                            AudioEngine.startMonitor()
                        }
                    }
                    if (hasRecordPermission() &&
                        AudioEngine.state().monitorEnabled
                    ) {
                        runBootStage(I18n.s(R.string.s287)) {
                            RecordingService.startReturn(this)
                        }
                    }
                    findViewById<View>(android.R.id.content).postDelayed({
                        if (!activityDestroyed && !isFinishing &&
                            activityResumed
                        ) {
                            runBootStage(I18n.s(R.string.s288)) {
                                maybeCheckUpdate()
                            }
                        }
                    }, 1500L)
                }
            }
        }, "sinal-abertura").start()
    }

    // A1: instância única singleTop. Toque na notificação ou no
    // atalho com o app aberto chega aqui, sem segunda Activity.
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (activityDestroyed || isFinishing) return
        if (engineReady) {
            engineState = AudioEngine.state()
            updateDynamic()
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        if (!engineReady) return
        AudioEngine.setForegroundListener(true)
        // A2: volta ao app só redesenha se algo mudou. A
        // enumeração continua, porque cabo pode ter entrado com
        // o app fora, mas sem mudança não há redesenho completo
        // nem remontagem da tela.
        var devicesChanged = false
        runBootStage(I18n.s(R.string.s289)) {
            devicesChanged = AudioEngine.refreshDevices()
        }
        runBootStage(I18n.s(R.string.s290)) {
            val file = pendingInstallFile
            if (file != null && file.exists() && ApkInstaller.canInstall(this)) {
                pendingInstallFile = null
                if (!ApkInstaller.installApk(this, file)) {
                    updateStatus =
                        I18n.s(R.string.s291) +
                            I18n.s(R.string.s292)
                    render()
                }
            }
        }
        if (tab == "rec" && hasRecordPermission()) {
            runBootStage(I18n.s(R.string.s143)) {
                AudioEngine.startMonitor()
            }
        }
        if (AudioEngine.state().monitorEnabled) {
            if (hasRecordPermission()) {
                runBootStage(I18n.s(R.string.s287)) {
                    RecordingService.startReturn(this)
                }
            } else {
                runBootStage(I18n.s(R.string.s293)) {
                    RecordingService.stopReturn(this)
                }
            }
        }
        if (tab == "lib") refreshLibraryAsync()
        if (devicesChanged || pendingInstallFile != null) {
            render()
        } else {
            engineState = AudioEngine.state()
            updateDynamic()
        }
    }

    override fun onPause() {
        activityResumed = false
        if (engineReady) AudioEngine.setForegroundListener(false)
        stopMicTest(renderAfter = false)
        super.onPause()
        scrollView?.let { scrollPositions[tab] = it.scrollY }
        // Prévia da guia pausa ao sair do app. Guia tocando
        // durante a gravação continua, com a tela apagada.
        if (engineReady) {
            runBootStage(I18n.s(R.string.s294)) {
                AudioEngine.pauseGuidePreview()
            }
        }
        if (engineReady && !engineState.recording && !engineState.calibrating) {
            runBootStage(I18n.s(R.string.s151)) {
                AudioEngine.stopMonitor()
            }
        }
    }

    override fun onDestroy() {
        stopMicTest(renderAfter = false)
        activityDestroyed = true
        // A5: callbacks de atualização pendentes morrem aqui.
        updateGeneration += 1
        UpdateChecker.cancelDownload()
        updateChecking = false
        updateDownloading = false
        if (engineReady) AudioEngine.setForegroundListener(false)
        runBootStage(I18n.s(R.string.s295)) {
            AudioEngine.removeListener(this)
        }
        runBootStage(I18n.s(R.string.s296)) { stopPlayer(releaseOnly = true) }
        if (engineReady && !engineState.recording) {
            runBootStage(I18n.s(R.string.s151)) {
                AudioEngine.stopMonitor()
            }
        }
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("aba", tab)
        outState.putBoolean("calibracao_aberta", calibrationOpen)
        outState.putString("reproduzindo", playerPath)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        scrollView?.let { scrollPositions[tab] = it.scrollY }
        render()
    }

    override fun onState(state: AudioEngine.State, structural: Boolean) {
        engineState = state
        if (!state.recording) {
            traceRenderMarked = false
            traceDynamicMarked = false
        }
        if (structural) {
            scrollView?.let { scrollPositions[tab] = it.scrollY }
            render()
            if (state.recording && !traceRenderMarked) {
                traceRenderMarked = true
                RecordingTrace.mark(
                    this,
                    I18n.s(R.string.s297),
                )
            }
        } else {
            runBootStage(I18n.s(R.string.s298)) { updateDynamic() }
            if (state.recording && !traceDynamicMarked) {
                traceDynamicMarked = true
                RecordingTrace.mark(
                    this,
                    I18n.s(R.string.s299),
                )
            }
        }
    }

    private fun wide(): Boolean =
        resources.configuration.screenWidthDp >= 600

    @Deprecated("Required on this API")
    override fun onBackPressed() {
        when {
            playerPath.isNotBlank() -> {
                stopPlayer(releaseOnly = false)
                render()
            }
            calibrationOpen -> {
                calibrationOpen = false
                render()
            }
            tabHistory.isNotEmpty() -> {
                animateTab = true
                tab = tabHistory.removeAt(tabHistory.lastIndex)
                afterTabChange()
                render()
            }
            tab != "rec" -> {
                animateTab = true
                tab = "rec"
                afterTabChange()
                render()
            }
            else -> {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
        }
    }

    private fun goTab(next: String) {
        if (next == tab) return
        scrollView?.let { scrollPositions[tab] = it.scrollY }
        tabHistory.add(tab)
        animateTab = true
        tab = next
        afterTabChange()
        render()
    }

    private fun afterTabChange() {
        stopMicTest(renderAfter = false)
        if (tab == "lib") refreshLibraryAsync()
        if (tab == "rec" || tab == "guide") {
            if (hasRecordPermission()) runBootStage(I18n.s(R.string.s143)) { AudioEngine.startMonitor() }
        } else if (!engineState.recording && !engineState.calibrating) {
            AudioEngine.stopMonitor()
        }
    }

    private fun hasRecordPermission(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestAudioPermissions() {
        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        requestPermissions(permissions.toTypedArray(), reqAudioPerms)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqAudioPerms) {
            val pendingMic = micPendingDirection
            micPendingDirection = null
            if (pendingMic != null && tab == "set") {
                if (hasRecordPermission()) {
                    startMicTest(pendingMic)
                } else {
                    micTestStatus = I18n.s(R.string.micdiag_permission_needed)
                }
            }
            if (hasRecordPermission() && tab == "rec") {
                runBootStage(I18n.s(R.string.s143)) { AudioEngine.startMonitor() }
            }
            if (AudioEngine.state().monitorEnabled) {
                if (hasRecordPermission()) {
                    runBootStage(I18n.s(R.string.s301)) {
                        RecordingService.startReturn(this)
                    }
                } else {
                    runBootStage(I18n.s(R.string.s293)) {
                        RecordingService.stopReturn(this)
                    }
                }
            }
            render()
        }
    }

    /**
     * Seletor de documento do Android para a faixa guia, só
     * áudio, sem permissão ampla de armazenamento. A
     * permissão de leitura daquele arquivo, persistente
     * quando o Android der, é pedida no motor.
     */
    private fun openGuidePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        }
        try {
            startActivityForResult(intent, reqGuideDocument)
        } catch (failure: ActivityNotFoundException) {
            recordStartupIssue(I18n.s(R.string.s302), failure)
            Toast.makeText(
                this,
                I18n.s(R.string.s303) +
                    I18n.s(R.string.s304),
                Toast.LENGTH_LONG,
            ).show()
            render()
        }
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != reqGuideDocument) return
        val uri = data?.data
        if (resultCode == RESULT_OK && uri != null) {
            safeAction(I18n.s(R.string.s305)) {
                AudioEngine.chooseGuideDocument(uri)
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    private fun text(
        value: String,
        size: Float,
        color: Int = palette.text,
        bold: Boolean = false,
        spacing: Float = 0f,
    ): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        if (spacing != 0f) letterSpacing = spacing
        includeFontPadding = false
    }

    private fun rounded(bg: Int, radius: Int, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radius).toFloat()
            setColor(bg)
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(palette.card, 18, palette.cardStroke)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { setMargins(0, 0, 0, dp(14)) }
    }

    private fun kicker(value: String): TextView =
        text(value, 15f, palette.text, true)

    private fun bigButton(
        label: String,
        primary: Boolean,
        enabled: Boolean = true,
        action: () -> Unit,
    ): TextView = text(
        label,
        14.5f,
        when {
            primary -> Color.WHITE
            themeMode == ThemeMode.CLARO -> redDark
            else -> palette.text
        },
        bold = true,
    ).apply {
        gravity = Gravity.CENTER
        background = if (primary) {
            rounded(red, 13)
        } else {
            rounded(
                palette.track,
                13,
                if (themeMode == ThemeMode.OLED) {
                    Color.argb(92, 255, 255, 255)
                } else {
                    palette.cardStroke
                },
            )
        }
        setPadding(dp(18), dp(12), dp(18), dp(12))
        minHeight = dp(48)
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.45f
        contentDescription = label
        if (enabled) setOnClickListener { safeAction(I18n.s(R.string.s306)) { action() } }
    }

    private fun smallButton(
        label: String,
        primary: Boolean = false,
        enabled: Boolean = true,
        action: () -> Unit,
    ): TextView = text(
        label,
        13f,
        if (primary) Color.WHITE else palette.text,
        bold = true,
    ).apply {
        gravity = Gravity.CENTER
        background = if (primary) {
            rounded(red, 999)
        } else {
            rounded(
                palette.inputBg,
                999,
                if (themeMode == ThemeMode.OLED) {
                    Color.argb(92, 255, 255, 255)
                } else {
                    palette.cardStroke
                },
            )
        }
        setPadding(dp(13), dp(9), dp(13), dp(9))
        minHeight = dp(48)
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.45f
        contentDescription = label
        if (enabled) setOnClickListener { safeAction(I18n.s(R.string.s306)) { action() } }
    }

    private fun buttonRow(buttons: List<View>): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            for ((index, button) in buttons.withIndex()) {
                addView(
                    button,
                    LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f,
                    ).apply {
                        if (index > 0) setMargins(dp(8), 0, 0, 0)
                    },
                )
            }
        }

    private fun spacer(heightDp: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(heightDp))
    }

    private fun formatDuration(ms: Long): String {
        val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    // O5: mesmo texto exibido, sem String.format nem Locale novo
    // no caminho quente. Cache do último valor, que é o caso do
    // tamanho gravando atualizado 20 vezes por segundo, e conta
    // inteira com arredondamento igual ao %.0f e %.1f anteriores.
    private var sizeCacheBytes = -1L
    private var sizeCacheText = ""

    private fun formatSize(bytes: Long): String {
        if (bytes == sizeCacheBytes) return sizeCacheText
        val text = when {
            bytes < 1024L -> I18n.s(R.string.s307, bytes)
            bytes < 1024L * 1024L ->
                ((bytes + 512L) / 1024L).toString() + " KB"
            else -> {
                val tenths = (bytes * 10L + 524288L) / 1048576L
                (tenths / 10L).toString() + "," +
                    (tenths % 10L).toString() + " MB"
            }
        }
        sizeCacheBytes = bytes
        sizeCacheText = text
        return text
    }

    private fun formatDb(db: Double): String =
        if (db <= -119.0) {
            I18n.s(R.string.s308)
        } else {
            String.format(Locale("pt", "BR"), "%.1f dB", db)
        }

    private fun formatDate(millis: Long): String =
        SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
            .format(Date(millis))

    private fun totalCompensationMs(): Long {
        if (!compensationEnabled) return 0L
        val measured = engineState.calibrationMs?.roundToInt() ?: 0
        return (measured + manualAdjustmentMs).toLong()
    }

    private inner class StageBackground : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        // O1: shader reaproveitado enquanto tamanho e tema não mudam.
        private var cachedShader: RadialGradient? = null
        private var cachedW = -1
        private var cachedH = -1
        private var cachedTheme: ThemeMode? = null
        override fun draw(canvas: Canvas) {
            try {
                drawInternal(canvas)
            } catch (error: Throwable) {
                Log.e("Riva", I18n.s(R.string.s309), error)
            }
        }

        private fun drawInternal(canvas: Canvas) {
            val bounds = bounds
            if (themeMode == ThemeMode.OLED) {
                paint.shader = null
                paint.color = Color.BLACK
                canvas.drawRect(bounds, paint)
                return
            }
            if (bounds.width() <= 0 || bounds.height() <= 0) {
                paint.shader = null
                paint.color = palette.bgBottom
                canvas.drawRect(bounds, paint)
                return
            }
            if (cachedShader == null || cachedW != bounds.width() ||
                cachedH != bounds.height() || cachedTheme != themeMode
            ) {
                cachedW = bounds.width()
                cachedH = bounds.height()
                cachedTheme = themeMode
                cachedShader = RadialGradient(
                    bounds.width() / 2f,
                    0f,
                    maxOf(1f, maxOf(bounds.width(), bounds.height()) * 1.1f),
                    intArrayOf(palette.bgTop, palette.bgMid, palette.bgBottom),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            paint.shader = cachedShader
            canvas.drawRect(bounds, paint)
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
        @Deprecated("obrigatório na API")
        override fun getOpacity(): Int = android.graphics.PixelFormat.OPAQUE
    }

    // Só chamar depois de setContentView. Antes de a tela existir,
    // window.insetsController quebra por dentro do Android ao
    // procurar a decorView, e o ?. do Kotlin não protege esse
    // acesso. Foi a causa provada da falha de abertura da v0.1.0,
    // mostrada pelo diagnóstico da v0.1.1 na captura do Harley.
    private fun prepareWindow() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    // Só chamar depois de setContentView, pelo mesmo motivo acima.
    private fun applySystemBars() {
        window.statusBarColor = if (themeMode == ThemeMode.OLED) {
            Color.BLACK
        } else {
            Color.TRANSPARENT
        }
        window.navigationBarColor = if (themeMode == ThemeMode.OLED) {
            Color.BLACK
        } else {
            Color.TRANSPARENT
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val appearance = if (palette.lightBars) {
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            } else {
                0
            }
            window.insetsController?.setSystemBarsAppearance(
                appearance,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        } else {
            @Suppress("DEPRECATION")
            var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            if (palette.lightBars && Build.VERSION.SDK_INT >= 23) {
                @Suppress("DEPRECATION")
                flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
            if (palette.lightBars && Build.VERSION.SDK_INT >= 26) {
                @Suppress("DEPRECATION")
                flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }
    }

    private fun render() {
        try {
            renderInternal()
        } catch (error: Throwable) {
            recordStartupIssue(I18n.s(R.string.s310), error)
            renderFallback(error)
        }
    }

    private fun renderFallback(error: Throwable) {
        try {
            val lines = mutableListOf<String>()
            lines.add("Riva")
            lines.add("")
            lines.add(I18n.s(R.string.s311))
            lines.add(I18n.s(R.string.s312))
            lines.add("")
            lines.addAll(startupIssues)
            if (startupIssues.isEmpty()) {
                lines.add(
                    I18n.s(R.string.s313) + error.javaClass.simpleName +
                        ": " + (error.message ?: I18n.s(R.string.s002)),
                )
            }
            lines.add("")
            lines.add(I18n.s(R.string.s314))
            val message = TextView(this).apply {
                text = lines.joinToString("\n")
                textSize = 16f
                setTextColor(Color.parseColor("#FFF5F5"))
                setPadding(dp(24), dp(48), dp(24), dp(48))
                setOnClickListener { safeAction(I18n.s(R.string.s315)) { render() } }
            }
            val scroll = ScrollView(this).apply {
                setBackgroundColor(Color.parseColor("#0D0A0C"))
                addView(message)
            }
            setContentView(scroll)
            prepareWindow()
            applySystemBars()
        } catch (fallbackError: Throwable) {
            Log.e("Riva", I18n.s(R.string.s316), fallbackError)
            val message = TextView(this).apply {
                text = I18n.s(R.string.s317) +
                    error.javaClass.simpleName + ": " +
                    (error.message ?: I18n.s(R.string.s002))
                textSize = 16f
                setPadding(dp(24), dp(48), dp(24), dp(48))
            }
            setContentView(message)
        }
    }

    private fun startupIssueCard(): View? {
        val lines = mutableListOf<String>()
        lines.addAll(startupIssues)
        if (engineState.diagnosticError.isNotBlank()) {
            lines.add(engineState.diagnosticError)
        }
        RecordingStore.lastError?.let { lines.add(it) }
        RustCore.loadError?.let { lines.add(it) }
        val traceIssue = RecordingTrace.issueText(
            this,
            engineState.recording,
        )
        traceIssue?.let { lines.add(it) }
        if (lines.isEmpty()) return null
        val card = card()
        card.addView(kicker(I18n.s(R.string.s318)))
        card.addView(spacer(6))
        card.addView(
            text(
                I18n.s(R.string.s319) +
                    I18n.s(R.string.s320),
                14f,
                palette.text,
                bold = true,
            ),
        )
        card.addView(spacer(6))
        card.addView(text(lines.distinct().joinToString("\n"), 13f, palette.subText))
        if (traceIssue != null) {
            card.addView(spacer(10))
            card.addView(
                smallButton(I18n.s(R.string.s321)) {
                    RecordingTrace.acknowledge(this)
                    render()
                },
            )
        }
        return card
    }

    private fun renderInternal() {
        meterView = null
        peakText = null
        rmsText = null
        meterView2 = null
        peakText2 = null
        rmsText2 = null
        timerText = null
        sizeText = null
        statusPill = null
        playerSeek = null
        playerTime = null
        playerButton = null
        updateProgressBar = null
        updateStatusText = null
        returnStatusText = null
        guideStatusText = null
        guidePositionText = null
        waveView1 = null
        waveView2 = null
        smartTimerText = null
        libraryWaves.clear()

        val frame = FrameLayout(this).apply { background = StageBackground() }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Respiro inicial antes de os insets chegarem. No
            // celular, 148dp embaixo cobrem a barra flutuante,
            // cerca de 84dp de altura mais 14dp de margem, com
            // folga para o fim da rolagem passar inteiro dela.
            if (wide()) {
                setPadding(dp(22), dp(24), dp(22), dp(28))
            } else {
                setPadding(dp(18), dp(24), dp(18), dp(122))
            }
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(
                column,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        scrollView = scroll
        if (wide()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val rail = sideRail()
            railView = rail
            row.addView(
                rail,
                LinearLayout.LayoutParams(
                    dp(200),
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            row.addView(
                scroll,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    1f,
                ),
            )
            frame.addView(
                row,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        } else {
            frame.addView(
                scroll,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            val nav = bottomNav()
            floatingNav = nav
            frame.addView(nav)
        }
        frame.setOnApplyWindowInsetsListener { view, insets ->
            val top: Int
            val bottom: Int
            val left: Int
            val right: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                top = bars.top
                bottom = bars.bottom
                left = bars.left
                right = bars.right
            } else {
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
                @Suppress("DEPRECATION")
                left = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                right = insets.systemWindowInsetRight
            }
            if (wide()) {
                column.setPadding(
                    dp(22),
                    top + dp(24),
                    right + dp(22),
                    bottom + dp(28),
                )
            } else {
                column.setPadding(
                    left + dp(18),
                    top + dp(24),
                    right + dp(18),
                    bottom + dp(122),
                )
                floatingNav?.let { nav ->
                    val params = nav.layoutParams as FrameLayout.LayoutParams
                    params.bottomMargin = bottom + dp(14)
                    nav.layoutParams = params
                }
            }
            railPadding?.invoke(top, bottom, left)
            view.invalidate()
            insets
        }
        column.addView(topBar())
        startupIssueCard()?.let { column.addView(it) }
        updateBanner()?.let { column.addView(it) }
        when (tab) {
            "guide" -> guideTab(column)
            "lib" -> libraryTab(column)
            "set" -> settingsTab(column)
            else -> recordTab(column)
        }
        setContentView(frame)
        // Animação suave, padrão dele: aba entra em 320 ms com
        // desaceleração, sem salto da barra. Mudança de contexto
        // da barra, gravando ou parado, entra item a item em
        // cascata de 40 ms, cada um em 300 ms, sem atrasar toque
        // nem voltar, porque a tela já está montada e clicável.
        val ease = DecelerateInterpolator(1.6f)
        if (animateTab) {
            animateTab = false
            column.alpha = 0f
            column.translationY = dp(12).toFloat()
            column.animate().alpha(1f).translationY(0f)
                .setDuration(320L).setInterpolator(ease).start()
        }
        val recordingNow = engineState.recording
        // Item Guia entrando ou saindo da barra anima igual às
        // outras mudanças de contexto: 320 ms com desaceleração
        // e cascata, clicável durante, sem salto.
        val guideVisibleNow = tab == "guide" || recordingNow || wide()
        val navContextChanged =
            (lastNavRecording != null && lastNavRecording != recordingNow) ||
                (lastNavGuideVisible != null &&
                    lastNavGuideVisible != guideVisibleNow)
        if (navContextChanged) {
            val bar = (floatingNav ?: railView) as? ViewGroup
            if (bar != null) {
                for (i in 0 until bar.childCount) {
                    val item = bar.getChildAt(i)
                    item.alpha = 0f
                    item.translationY = dp(10).toFloat()
                    item.scaleX = 0.92f
                    item.scaleY = 0.92f
                    item.animate().alpha(1f).translationY(0f)
                        .scaleX(1f).scaleY(1f)
                        .setStartDelay(i * 40L)
                        .setDuration(320L).setInterpolator(ease).start()
                }
            }
        }
        lastNavRecording = recordingNow
        lastNavGuideVisible = guideVisibleNow
        prepareWindow()
        applySystemBars()
        val restore = scrollPositions[tab] ?: 0
        if (restore > 0) {
            scroll.post { scroll.scrollTo(0, restore) }
        }
        updateDynamic()
    }


    private fun tabLabel(key: String): String = when (key) {
        "guide" -> I18n.s(R.string.riva_guide_tab)
        "lib" -> I18n.s(R.string.s322)
        "set" -> I18n.s(R.string.s323)
        else -> I18n.s(R.string.s279)
    }

    private fun logoView(size: Float): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(text("Riva", size, palette.text, bold = true))
            addView(text(".", size, red, bold = true))
        }

    private fun topBar(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(4), 0, dp(4), dp(10))
        }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (!wide()) {
            titles.addView(logoView(27f))
        }
        titles.addView(
            text(tabLabel(tab), 24f, palette.text, bold = true),
        )
        titles.addView(
            text(
                I18n.s(R.string.riva_subtitle),
                13.5f,
                palette.muted,
            ).apply { setPadding(0, dp(3), 0, 0) },
        )
        row.addView(
            titles,
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ),
        )
        val pillLabel = when {
            engineState.recording -> I18n.s(R.string.riva_recording)
            engineState.selected != null -> engineState.selected!!.name
            else -> I18n.s(R.string.riva_no_usb_pill)
        }
        val pill = text(
            "●  " + pillLabel,
            12f,
            when {
                engineState.recording -> Color.WHITE
                engineState.selected != null -> palette.good
                else -> palette.muted
            },
            bold = true,
        ).apply {
            background = rounded(
                if (engineState.recording) red else palette.track,
                999,
            )
            setPadding(dp(11), dp(6), dp(11), dp(6))
            maxLines = 1
            maxWidth = dp(170)
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        statusPill = pill
        row.addView(pill)
        return row
    }

    private inner class NavIconView(
        private val name: String,
        private val iconColor: Int,
    ) : View(this) {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = iconColor
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = iconColor
        }
        // O1: objetos de desenho reaproveitados entre quadros.
        private val rect = RectF()
        private val path = android.graphics.Path()

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            setMeasuredDimension(dp(20), dp(20))
        }

        override fun onDraw(canvas: Canvas) {
            try {
                onDrawInternal(canvas)
            } catch (error: Throwable) {
                Log.e("Riva", I18n.s(R.string.s333), error)
            }
        }

        private fun onDrawInternal(canvas: Canvas) {
            if (width <= 0 || height <= 0) return
            val unit = width / 24f
            fun roundRect(x: Float, y: Float, x2: Float, y2: Float, radius: Float) {
                rect.set(x * unit, y * unit, x2 * unit, y2 * unit)
                canvas.drawRoundRect(
                    rect,
                    radius * unit,
                    radius * unit,
                    stroke,
                )
            }
            fun line(x: Float, y: Float, x2: Float, y2: Float) {
                canvas.drawLine(x * unit, y * unit, x2 * unit, y2 * unit, stroke)
            }
            fun dot(x: Float, y: Float, radius: Float) {
                canvas.drawCircle(x * unit, y * unit, radius * unit, fill)
            }
            when (name) {
                "rec" -> {
                    roundRect(9f, 3f, 15f, 14f, 3f)
                    rect.set(5.5f * unit, 8f * unit, 18.5f * unit, 18f * unit)
                    canvas.drawArc(
                        rect,
                        0f,
                        180f,
                        false,
                        stroke,
                    )
                    line(12f, 18f, 12f, 21f)
                }
                "guide" -> {
                    path.reset()
                    path.apply {
                        moveTo(4f * unit, 10f * unit)
                        lineTo(8f * unit, 10f * unit)
                        lineTo(13f * unit, 6f * unit)
                        lineTo(13f * unit, 18f * unit)
                        lineTo(8f * unit, 14f * unit)
                        lineTo(4f * unit, 14f * unit)
                        close()
                    }
                    canvas.drawPath(path, stroke)
                    rect.set(14f * unit, 8f * unit, 20f * unit, 16f * unit)
                    canvas.drawArc(
                        rect,
                        -60f,
                        120f,
                        false,
                        stroke,
                    )
                    rect.set(15f * unit, 5f * unit, 22f * unit, 19f * unit)
                    canvas.drawArc(
                        rect,
                        -60f,
                        120f,
                        false,
                        stroke,
                    )
                }
                "lib" -> {
                    roundRect(5f, 3f, 19f, 21f, 2f)
                    line(9f, 3f, 9f, 21f)
                }
                else -> {
                    line(5f, 7f, 14f, 7f)
                    line(18f, 7f, 19f, 7f)
                    line(5f, 12f, 8f, 12f)
                    line(12f, 12f, 19f, 12f)
                    line(5f, 17f, 16f, 17f)
                    canvas.drawCircle(16f * unit, 7f * unit, 2f * unit, stroke)
                    canvas.drawCircle(10f * unit, 12f * unit, 2f * unit, stroke)
                    canvas.drawCircle(18f * unit, 17f * unit, 2f * unit, stroke)
                }
            }
        }
    }

    /**
     * Barra inferior inteligente. Parado: gravar, biblioteca
     * e ajustes, com guia e retorno aparecendo quando a tela
     * atual é a deles. Gravando: a barra vira o controle da
     * gravação, parar, tempo, guia e retorno.
     */
    private fun bottomNav(): View {
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded(palette.navBg, 20, palette.cardStroke)
            elevation = dp(10).toFloat()
            clipToOutline = true
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        if (engineState.recording) {
            val stop = text(
                "■  " + I18n.s(R.string.riva_stop),
                13f,
                Color.WHITE,
                bold = true,
            ).apply {
                gravity = Gravity.CENTER
                background = rounded(red, 15)
                setPadding(dp(10), dp(11), dp(10), dp(11))
                minHeight = dp(48)
                contentDescription = I18n.s(R.string.riva_stop)
                setOnClickListener {
                    safeAction(I18n.s(R.string.s442)) {
                        RecordingService.stop(this@MainActivity)
                    }
                }
            }
            nav.addView(
                stop,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1.2f,
                ),
            )
            val timer = text(
                formatDuration(engineState.elapsedMs),
                15f,
                palette.text,
                bold = true,
            ).apply { gravity = Gravity.CENTER }
            smartTimerText = timer
            nav.addView(
                timer,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f,
                ),
            )
            val guide = text(
                I18n.s(R.string.riva_guide_title),
                12f,
                if (tab == "guide") red else palette.muted,
                bold = true,
            ).apply {
                gravity = Gravity.CENTER
                background = if (tab == "guide") {
                    rounded(palette.accentSoft, 15)
                } else {
                    null
                }
                setPadding(dp(6), dp(11), dp(6), dp(11))
                minHeight = dp(48)
                maxLines = 1
                setOnClickListener {
                    safeAction(I18n.s(R.string.s334)) { goTab("guide") }
                }
            }
            nav.addView(
                guide,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f,
                ),
            )
            val monitor = text(
                I18n.s(R.string.riva_monitor),
                12f,
                if (engineState.monitorEnabled) palette.good else palette.muted,
                bold = true,
            ).apply {
                gravity = Gravity.CENTER
                background = if (engineState.monitorEnabled) {
                    rounded(palette.track, 15)
                } else {
                    null
                }
                setPadding(dp(6), dp(11), dp(6), dp(11))
                minHeight = dp(48)
                maxLines = 1
                setOnClickListener {
                    safeAction(I18n.s(R.string.s075)) {
                        toggleMonitorFromBar()
                    }
                }
            }
            nav.addView(
                monitor,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f,
                ),
            )
        } else {
            val keys = if (tab == "guide") {
                listOf("rec", "guide", "lib", "set")
            } else {
                listOf("rec", "lib", "set")
            }
            for (key in keys) {
                val active = tab == key
                val foreground = if (active) red else palette.muted
                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = if (active) {
                        rounded(palette.accentSoft, 15)
                    } else {
                        null
                    }
                    setPadding(dp(2), dp(9), dp(2), dp(9))
                    minimumHeight = dp(48)
                    contentDescription = tabLabel(key)
                    isSelected = active
                    setOnClickListener {
                        safeAction(I18n.s(R.string.s334)) { goTab(key) }
                    }
                }
                item.addView(
                    NavIconView(key, foreground),
                    LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                    },
                )
                item.addView(
                    text(tabLabel(key), 11f, foreground, bold = true).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, dp(3), 0, 0)
                        maxLines = 1
                    },
                )
                nav.addView(
                    item,
                    LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f,
                    ),
                )
            }
        }
        nav.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM,
        ).apply { setMargins(dp(14), 0, dp(14), dp(14)) }
        return nav
    }

    private fun toggleMonitorFromBar() {
        if (!hasRecordPermission()) {
            requestAudioPermissions()
            return
        }
        val next = !engineState.monitorEnabled
        AudioEngine.setMonitorEnabled(next)
        if (next) {
            RecordingService.startReturn(this)
        } else {
            RecordingService.stopReturn(this)
        }
    }

    private fun sideRail(): View {
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(palette.bgMid, 0)
            setPadding(dp(16), dp(26), dp(16), dp(26))
        }
        railPadding = { top, bottom, left ->
            rail.setPadding(left + dp(16), top + dp(26), dp(16), bottom + dp(26))
        }
        rail.addView(
            logoView(27f).apply { setPadding(dp(10), dp(2), 0, dp(2)) },
        )
        rail.addView(
            text(
                I18n.s(R.string.riva_subtitle),
                12f,
                palette.muted,
            ).apply { setPadding(dp(10), 0, dp(10), dp(14)) },
        )
        for (key in listOf("rec", "guide", "lib", "set")) {
            val active = tab == key
            val foreground = if (active) palette.text else palette.muted
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = if (active) {
                    rounded(palette.track, 12)
                } else {
                    null
                }
                setPadding(dp(12), dp(11), dp(12), dp(11))
                minimumHeight = dp(48)
                contentDescription = tabLabel(key)
                isSelected = active
                setOnClickListener {
                    safeAction(I18n.s(R.string.s334)) { goTab(key) }
                }
            }
            item.addView(NavIconView(key, foreground))
            item.addView(
                text(tabLabel(key), 15f, foreground, bold = true).apply {
                    setPadding(dp(10), 0, 0, 0)
                },
            )
            rail.addView(
                item,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(0, dp(3), 0, dp(3)) },
            )
        }
        if (engineState.recording) {
            rail.addView(spacer(16))
            val timer = text(
                formatDuration(engineState.elapsedMs),
                20f,
                palette.text,
                bold = true,
            ).apply { gravity = Gravity.CENTER }
            smartTimerText = timer
            rail.addView(timer)
            rail.addView(spacer(8))
            rail.addView(
                bigButton(I18n.s(R.string.riva_stop), primary = true) {
                    RecordingService.stop(this)
                },
            )
        }
        rail.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        return rail
    }

    /** Medidor simples da prévia: barra de 10dp com gradiente
     * verde, âmbar e vermelho, e linha de retenção de pico. */
    private inner class MeterView : View(this) {
        var peakDb: Double = -120.0
        var rmsDb: Double = -120.0
        var holdDb: Double = -120.0
        var clipping: Boolean = false

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        // O1: gradiente e retângulo reaproveitados entre quadros.
        private val rect = RectF()
        private var gradient: android.graphics.LinearGradient? = null
        private var gradientWidth = -1
        private var gradientTheme: ThemeMode? = null

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), dp(10))
        }

        private fun fraction(db: Double): Float =
            if (db.isNaN()) {
                0f
            } else {
                ((db + 60.0) / 60.0).toFloat().coerceIn(0f, 1f)
            }

        override fun onDraw(canvas: Canvas) {
            try {
                if (width <= 0 || height <= 0) return
                val radius = height / 2f
                paint.shader = null
                paint.color = palette.track
                rect.set(0f, 0f, width.toFloat(), height.toFloat())
                canvas.drawRoundRect(
                    rect,
                    radius,
                    radius,
                    paint,
                )
                val fillWidth = width * fraction(peakDb)
                if (fillWidth > dp(4)) {
                    if (gradient == null || gradientWidth != width ||
                        gradientTheme != themeMode
                    ) {
                        gradientWidth = width
                        gradientTheme = themeMode
                        gradient = android.graphics.LinearGradient(
                            0f,
                            0f,
                            width.toFloat(),
                            0f,
                            intArrayOf(
                                palette.good,
                                palette.good,
                                Color.parseColor("#E8A33D"),
                                red,
                            ),
                            floatArrayOf(0f, 0.55f, 0.82f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                    }
                    paint.shader = gradient
                    canvas.save()
                    canvas.clipRect(0f, 0f, fillWidth, height.toFloat())
                    rect.set(0f, 0f, width.toFloat(), height.toFloat())
                    canvas.drawRoundRect(
                        rect,
                        radius,
                        radius,
                        paint,
                    )
                    canvas.restore()
                    paint.shader = null
                }
                val holdX = width * fraction(holdDb)
                paint.color = if (clipping) red else palette.text
                paint.alpha = 140
                canvas.drawRect(
                    holdX - dp(1),
                    0f,
                    holdX + dp(1),
                    height.toFloat(),
                    paint,
                )
                paint.alpha = 255
            } catch (error: Throwable) {
                Log.e("Riva", I18n.s(R.string.s336), error)
            }
        }
    }

    /**
     * Onda real em colunas arredondadas, como na prévia. Ao
     * vivo rola com os picos capturados. Na biblioteca mostra
     * os picos guardados, com progresso e toque para ouvir
     * dali quando há ação de busca.
     */
    private inner class WaveView(
        private val heightDp: Int,
        private val activeColor: Int,
    ) : View(this) {
        var peaks: List<Float> = emptyList()
        var progress: Float = 0f
        var live: Boolean = false
        var onSeek: ((Float) -> Unit)? = null
        // Marcadores da gravação, fração 0 a 1 da duração.
        var markerFractions: List<Float> = emptyList()

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        // O1: retângulo reaproveitado, sem lista nova por quadro.
        private val rect = RectF()

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            setMeasuredDimension(
                MeasureSpec.getSize(widthSpec),
                dp(heightDp),
            )
        }

        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            val seek = onSeek ?: return super.onTouchEvent(event)
            if (event.action == android.view.MotionEvent.ACTION_UP &&
                width > 0
            ) {
                performClick()
                seek((event.x / width).coerceIn(0f, 1f))
                return true
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onDraw(canvas: Canvas) {
            try {
                if (width <= 0 || height <= 0) return
                val columns = 72
                val barWidth = width.toFloat() / columns
                val mid = height / 2f
                for (index in 0 until columns) {
                    val value = when {
                        live -> peaks.getOrNull(
                            peaks.size - columns + index,
                        ) ?: 0f
                        peaks.isEmpty() -> 0f
                        else -> {
                            val start = index * peaks.size / columns
                            val end = ((index + 1) * peaks.size / columns)
                                .coerceAtLeast(start + 1)
                                .coerceAtMost(peaks.size)
                            var peak = 0f
                            for (i in start until end) {
                                if (peaks[i] > peak) peak = peaks[i]
                            }
                            peak
                        }
                    }.coerceIn(0f, 1f)
                    val barHeight = maxOf(
                        dp(3).toFloat(),
                        value * (height - dp(14)),
                    )
                    paint.color = when {
                        live && engineState.recording -> activeColor
                        !live && index.toFloat() / columns <= progress &&
                            progress > 0f -> activeColor
                        else -> palette.wave
                    }
                    val left = index * barWidth + dp(1.5f.toInt())
                    rect.set(
                        left,
                        mid - barHeight / 2f,
                        left + barWidth - dp(3),
                        mid + barHeight / 2f,
                    )
                    canvas.drawRoundRect(
                        rect,
                        dp(3).toFloat(),
                        dp(3).toFloat(),
                        paint,
                    )
                }
                if (markerFractions.isNotEmpty()) {
                    paint.color = red
                    for (fraction in markerFractions) {
                        val x = fraction.coerceIn(0f, 1f) * width
                        canvas.drawRect(
                            x - dp(1),
                            0f,
                            x + dp(1),
                            height.toFloat(),
                            paint,
                        )
                        canvas.drawCircle(x, dp(4).toFloat(), dp(3).toFloat(), paint)
                    }
                }
            } catch (error: Throwable) {
                Log.e("Riva", I18n.s(R.string.s336), error)
            }
        }
    }

    /** Botão circular de gravar da prévia: 76dp, anel suave,
     * ponto branco que vira quadrado gravando. */
    private inner class RecordButtonView(
        private val recording: Boolean,
        private val enabledState: Boolean,
    ) : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val rect = RectF()

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            setMeasuredDimension(dp(76), dp(76))
        }

        override fun onDraw(canvas: Canvas) {
            try {
                val center = width / 2f
                paint.color = palette.accentSoft
                canvas.drawCircle(center, center, center, paint)
                paint.color = red
                alpha = if (enabledState) 1f else 0.45f
                canvas.drawCircle(center, center, center - dp(4), paint)
                paint.color = Color.WHITE
                if (recording) {
                    val half = dp(11).toFloat()
                    rect.set(
                        center - half,
                        center - half,
                        center + half,
                        center + half,
                    )
                    canvas.drawRoundRect(
                        rect,
                        dp(6).toFloat(),
                        dp(6).toFloat(),
                        paint,
                    )
                } else {
                    canvas.drawCircle(
                        center,
                        center,
                        dp(13).toFloat(),
                        paint,
                    )
                }
            } catch (error: Throwable) {
                Log.e("Riva", I18n.s(R.string.s336), error)
            }
        }
    }

    private fun returnStatusLabel(): String {
        val state = engineState
        val lines = mutableListOf<String>()
        when {
            state.monitorError.isNotBlank() -> lines.add(state.monitorError)
            !state.monitorEnabled -> lines.add(I18n.s(R.string.s337))
            state.monitorActive && state.monitorRoutedName.isNotBlank() ->
                lines.add(
                    I18n.s(R.string.s338) + state.monitorRoutedName +
                        I18n.s(R.string.s339),
                )
            state.monitorActive && state.monitorPreferredName.isNotBlank() ->
                lines.add(
                    I18n.s(R.string.s340) + state.monitorPreferredName +
                        I18n.s(R.string.s341),
                )
            state.monitorActive ->
                lines.add(I18n.s(R.string.s342))
            state.monitorSource == 2 && state.secondSelected == null ->
                lines.add(I18n.s(R.string.s343))
            state.monitorSource == 2 && !state.secondRoutedVerified ->
                lines.add(
                    I18n.s(R.string.s344),
                )
            state.selected == null && state.monitorSource != 2 ->
                lines.add(I18n.s(R.string.s345))
            !state.routedVerified && state.monitorSource != 2 ->
                lines.add(
                    I18n.s(R.string.s346),
                )
            else -> lines.add(I18n.s(R.string.s347))
        }
        if (state.monitorEnabled || state.monitorActive) {
            lines.add(
                I18n.s(R.string.s348) +
                    state.monitorWrittenFrames +
                    I18n.s(R.string.s349) +
                    state.monitorDroppedFrames + ".",
            )
            val media = if (state.monitorMediaVolumePercent >= 0) {
                state.monitorMediaVolumePercent.toString() + "%"
            } else {
                I18n.s(R.string.s350)
            }
            lines.add(
                I18n.s(R.string.s351) + state.monitorVolumePercent +
                    I18n.s(R.string.s352) + media +
                    I18n.s(R.string.s353),
            )
            if (state.monitorMediaVolumePercent == 0) {
                lines.add(
                    I18n.s(R.string.s354) +
                        I18n.s(R.string.s355),
                )
            }
        }
        return lines.joinToString("\n")
    }

    private fun guideStatusLabel(): String {
        val state = engineState
        val lines = mutableListOf<String>()
        if (state.guideError.isNotBlank()) {
            lines.add(state.guideError)
        }
        when {
            state.guideCountingDown -> {
                val seconds = (
                    (state.guideCountdownRemainingMs + 999L) / 1000L
                    ).coerceIn(1L, 3L)
                lines.add(
                    I18n.s(R.string.s356, seconds) +
                        I18n.s(R.string.s357),
                )
            }
            state.guidePlaying -> lines.add(
                I18n.s(R.string.s358) +
                    if (state.guideOutputName.isNotBlank()) {
                        I18n.s(R.string.s359) + state.guideOutputName
                    } else {
                        ""
                    } +
                    if (state.recording) {
                        I18n.s(R.string.s360)
                    } else {
                        I18n.s(R.string.s361)
                    },
            )
            state.guidePaused -> lines.add(
                I18n.s(R.string.s362) +
                    if (state.recording) {
                        I18n.s(R.string.s363) +
                            I18n.s(R.string.s364)
                    } else {
                        ""
                    },
            )
            state.guideFinished -> lines.add(
                I18n.s(R.string.s365) +
                    if (state.recording) {
                        I18n.s(R.string.s366)
                    } else {
                        ""
                    },
            )
            state.guideName.isBlank() -> lines.add(
                I18n.s(R.string.s367),
            )
            !state.guideReady -> lines.add(
                I18n.s(R.string.s368),
            )
            state.guideEnabled && state.guideCountdownEnabled ->
                lines.add(
                    I18n.s(R.string.s369) +
                        I18n.s(R.string.s370) +
                        I18n.s(R.string.s371),
                )
            state.guideEnabled -> lines.add(
                I18n.s(R.string.s372),
            )
            else -> lines.add(
                I18n.s(R.string.s373) +
                    I18n.s(R.string.s374),
            )
        }
        return lines.joinToString("\n")
    }

    private fun guidePositionLabel(): String {
        val state = engineState
        if (state.guideName.isBlank()) return ""
        val base = if (state.guideDurationMs > 0L) {
            I18n.s(R.string.s375) + formatDuration(state.guidePositionMs) +
                I18n.s(R.string.s376) + formatDuration(state.guideDurationMs)
        } else {
            I18n.s(R.string.s375) + formatDuration(state.guidePositionMs) +
                I18n.s(R.string.s377)
        }
        return if (state.guideLoopEnabled) {
            base + " · " + I18n.s(
                R.string.riva_loop_rounds,
                state.guideLoopRounds,
            )
        } else {
            base
        }
    }

    private fun updateDynamic() {
        statusPill?.text = "●  " + when {
            engineState.recording -> I18n.s(R.string.riva_recording)
            engineState.selected != null -> engineState.selected!!.name
            else -> I18n.s(R.string.riva_no_usb_pill)
        }
        meterView?.let { meter ->
            meter.peakDb = engineState.peakDb
            meter.rmsDb = engineState.rmsDb
            meter.holdDb = engineState.peakHoldDb
            meter.clipping = engineState.clippingSamples > 0
            meter.invalidate()
        }
        val nums1 = I18n.s(R.string.riva_peak) + " " +
            formatDb(engineState.peakHoldDb) + "    " +
            I18n.s(R.string.riva_rms) + " " +
            formatDb(engineState.rmsDb) +
            if (engineState.clippingSamples > 0) {
                "    clip " + engineState.clippingSamples
            } else {
                ""
            }
        peakText?.text = nums1
        waveView1?.let { wave ->
            wave.peaks = engineState.wave1
            wave.invalidate()
        }
        meterView2?.let { meter ->
            meter.peakDb = engineState.secondPeakDb
            meter.rmsDb = engineState.secondRmsDb
            meter.holdDb = engineState.secondPeakHoldDb
            meter.clipping = engineState.secondClippingSamples > 0
            meter.invalidate()
        }
        peakText2?.text = I18n.s(R.string.riva_peak) + " " +
            formatDb(engineState.secondPeakHoldDb) + "    " +
            I18n.s(R.string.riva_rms) + " " +
            formatDb(engineState.secondRmsDb) +
            if (engineState.secondClippingSamples > 0) {
                "    clip " + engineState.secondClippingSamples
            } else {
                ""
            }
        waveView2?.let { wave ->
            wave.peaks = engineState.wave2
            wave.invalidate()
        }
        timerText?.text = formatDuration(engineState.elapsedMs)
        smartTimerText?.text = formatDuration(engineState.elapsedMs)
        sizeText?.text = if (engineState.recording) {
            formatSize(engineState.bytesWritten)
        } else {
            ""
        }
        updateProgressBar?.let { bar ->
            val progress = updateProgress
            if (progress == null) {
                bar.isIndeterminate = true
            } else {
                bar.isIndeterminate = false
                bar.progress = progress
            }
        }
        updateStatusText?.text = updateStatus
        returnStatusText?.text = returnStatusLabel()
        guideStatusText?.text = guideStatusLabel()
        guidePositionText?.text = guidePositionLabel()
    }

    private fun twoColumns(left: LinearLayout, right: LinearLayout): View {
        if (resources.configuration.screenWidthDp < 840) {
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(left)
                addView(right)
            }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            addView(
                left,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply { setMargins(0, 0, dp(7), 0) },
            )
            addView(
                right,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply { setMargins(dp(7), 0, 0, 0) },
            )
        }
    }

    private fun columnOf(vararg views: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            for (view in views) addView(view)
        }

    private fun recordTab(column: LinearLayout) {
        if (engineState.error.isNotBlank()) {
            column.addView(messageCard(engineState.error, isError = true))
        } else if (engineState.message.isNotBlank()) {
            column.addView(messageCard(engineState.message, isError = false))
        }
        if (engineState.silenceWarning.isNotBlank()) {
            column.addView(
                messageCard(engineState.silenceWarning, isError = true),
            )
        }
        val left = columnOf(inputCard(), secondInputCard())
        val right = columnOf(levelCard(), recordCard())
        column.addView(twoColumns(left, right))
    }

    private fun guideTab(column: LinearLayout) {
        if (engineState.error.isNotBlank()) {
            column.addView(messageCard(engineState.error, isError = true))
        }
        column.addView(twoColumns(columnOf(guideCard()), columnOf(returnCard())))
    }

    private fun messageCard(message: String, isError: Boolean): View {
        val card = card()
        card.addView(
            text(
                message,
                13.5f,
                if (isError) red else palette.text,
                bold = isError,
            ),
        )
        return card
    }

    private inner class RadioView(private val selected: Boolean) : View(this) {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
            color = if (selected) red else palette.muted
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = red
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            setMeasuredDimension(dp(19), dp(19))
        }

        override fun onDraw(canvas: Canvas) {
            if (width <= 0 || height <= 0) return
            val center = width / 2f
            canvas.drawCircle(center, center, dp(8).toFloat(), stroke)
            if (selected) {
                canvas.drawCircle(center, center, dp(4).toFloat(), fill)
            }
        }
    }

    private fun deviceRow(
        device: AudioEngine.UsbInput,
        selected: Boolean,
        confirmed: Boolean,
        blockedLabel: String,
        action: () -> Unit,
    ): View {
        val blocked = blockedLabel.isNotBlank() && !selected
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(
                if (selected) palette.accentSoft else palette.card,
                14,
                if (selected) red else palette.cardStroke,
            )
            setPadding(dp(14), dp(12), dp(14), dp(12))
            contentDescription = device.name
            isSelected = selected
            alpha = if (blocked) 0.5f else 1f
            if (!engineState.recording && !blocked) {
                setOnClickListener {
                    safeAction(I18n.s(R.string.s396)) { action() }
                }
            }
        }
        row.addView(
            RadioView(selected),
            LinearLayout.LayoutParams(dp(19), dp(19)).apply {
                setMargins(0, 0, dp(12), 0)
            },
        )
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        labels.addView(text(device.name, 15f, palette.text, bold = true))
        val detail = if (blocked) {
            device.detail + " · " + blockedLabel
        } else {
            device.detail
        }
        labels.addView(
            text(detail, 12.5f, palette.muted).apply {
                setPadding(0, dp(1), 0, 0)
            },
        )
        row.addView(
            labels,
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ),
        )
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(0, dp(10), 0, 0) },
            )
        }
    }

    private fun inputCard(): View {
        val card = card()
        card.addView(kicker(I18n.s(R.string.riva_input)))
        card.addView(
            text(
                I18n.s(R.string.riva_input_sub),
                13.5f,
                palette.muted,
            ).apply { setPadding(0, dp(4), 0, 0) },
        )
        if (!hasRecordPermission()) {
            card.addView(spacer(12))
            card.addView(
                text(
                    I18n.s(R.string.riva_permission),
                    13.5f,
                    palette.muted,
                ),
            )
            card.addView(spacer(10))
            card.addView(
                bigButton(
                    I18n.s(R.string.riva_permission_btn),
                    primary = true,
                ) {
                    requestAudioPermissions()
                },
            )
        }
        for (device in engineState.devices) {
            val selected = device.key == engineState.selectedKey
            card.addView(
                deviceRow(
                    device = device,
                    selected = selected,
                    confirmed = engineState.routedVerified,
                    blockedLabel = if (engineState.secondEnabled &&
                        device.key == engineState.secondSelectedKey
                    ) {
                        I18n.s(R.string.riva_blocked_track2)
                    } else {
                        ""
                    },
                ) {
                    AudioEngine.select(device.key)
                    if (hasRecordPermission()) {
                        runBootStage(I18n.s(R.string.s143)) {
                            AudioEngine.startMonitor()
                        }
                    }
                },
            )
        }
        if (engineState.devices.none { it.isUsb }) {
            card.addView(spacer(12))
            card.addView(
                text(
                    I18n.s(R.string.riva_no_usb),
                    13.5f,
                    palette.muted,
                ).apply { gravity = Gravity.CENTER },
            )
        }
        return card
    }

    private fun styledSwitch(
        checked: Boolean,
        enabled: Boolean,
        description: String,
        action: (Boolean) -> Unit,
    ): Switch = Switch(this).apply {
        isChecked = checked
        isEnabled = enabled
        contentDescription = description
        thumbTintList = ColorStateList.valueOf(Color.WHITE)
        trackTintList = ColorStateList.valueOf(
            if (checked) red else palette.track,
        )
        setOnCheckedChangeListener { _, value ->
            safeAction(description) { action(value) }
        }
    }

    private fun secondInputCard(): View {
        val card = card()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        titles.addView(kicker(I18n.s(R.string.riva_track2)))
        titles.addView(
            text(
                I18n.s(R.string.riva_track2_sub),
                13.5f,
                palette.muted,
            ).apply { setPadding(0, dp(4), 0, 0) },
        )
        header.addView(
            titles,
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ),
        )
        header.addView(
            styledSwitch(
                checked = engineState.secondEnabled,
                enabled = !engineState.recording,
                description = I18n.s(R.string.riva_track2),
            ) { checked ->
                AudioEngine.setSecondEnabled(checked)
                if (checked && hasRecordPermission()) {
                    runBootStage(I18n.s(R.string.s418)) {
                        AudioEngine.startMonitor()
                    }
                }
            },
        )
        card.addView(header)
        if (engineState.secondEnabled) {
            for (device in engineState.devices) {
                val selected = device.key == engineState.secondSelectedKey
                card.addView(
                    deviceRow(
                        device = device,
                        selected = selected,
                        confirmed = engineState.secondRoutedVerified,
                        blockedLabel = if (
                            device.key == engineState.selectedKey
                        ) {
                            I18n.s(R.string.riva_blocked_track1)
                        } else {
                            ""
                        },
                    ) {
                        AudioEngine.selectSecond(device.key)
                        if (hasRecordPermission()) {
                            runBootStage(I18n.s(R.string.s418)) {
                                AudioEngine.startMonitor()
                            }
                        }
                    },
                )
            }
            card.addView(spacer(12))
            val meter = MeterView().apply {
                peakDb = engineState.secondPeakDb
                rmsDb = engineState.secondRmsDb
                holdDb = engineState.secondPeakHoldDb
                clipping = engineState.secondClippingSamples > 0
                contentDescription = I18n.s(R.string.s438)
            }
            meterView2 = meter
            card.addView(
                meter,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(10),
                ),
            )
            val nums = text("", 12.5f, palette.muted)
            rmsText2 = nums
            peakText2 = nums
            card.addView(spacer(8))
            card.addView(nums)
            val wave = WaveView(52, palette.good).apply {
                peaks = engineState.wave2
                live = true
            }
            waveView2 = wave
            card.addView(spacer(10))
            card.addView(
                wave,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(52),
                ),
            )
            if (engineState.secondError.isNotBlank()) {
                card.addView(spacer(8))
                card.addView(
                    text(engineState.secondError, 13f, red, bold = true),
                )
            }
        }
        return card
    }

    private fun levelCard(): View {
        val card = card()
        card.addView(kicker(I18n.s(R.string.riva_level)))
        card.addView(spacer(12))
        val meter = MeterView().apply {
            peakDb = engineState.peakDb
            rmsDb = engineState.rmsDb
            holdDb = engineState.peakHoldDb
            clipping = engineState.clippingSamples > 0
            contentDescription = I18n.s(R.string.s430)
        }
        meterView = meter
        card.addView(
            meter,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(10),
            ),
        )
        val nums = text("", 12.5f, palette.muted)
        peakText = nums
        rmsText = nums
        card.addView(spacer(8))
        card.addView(nums)
        val wave = WaveView(86, red).apply {
            peaks = engineState.wave1
            live = true
        }
        waveView1 = wave
        card.addView(spacer(10))
        card.addView(
            wave,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(86),
            ),
        )
        return card
    }

    private fun recordCard(): View {
        val card = card()
        card.gravity = Gravity.CENTER_HORIZONTAL
        card.setPadding(dp(16), dp(18), dp(16), dp(20))
        val timer = text(
            formatDuration(engineState.elapsedMs),
            34f,
            palette.text,
            bold = true,
        ).apply { gravity = Gravity.CENTER }
        timerText = timer
        card.addView(timer)
        val size = text("", 12.5f, palette.muted)
        sizeText = size
        card.addView(size.apply { gravity = Gravity.CENTER })
        card.addView(spacer(8))
        val canRecord = engineState.recording ||
            (hasRecordPermission() && engineState.routedVerified &&
                (!engineState.secondEnabled ||
                    engineState.secondRoutedVerified))
        val button = RecordButtonView(
            recording = engineState.recording,
            enabledState = canRecord || !hasRecordPermission(),
        ).apply {
            contentDescription = if (engineState.recording) {
                I18n.s(R.string.riva_stop)
            } else {
                I18n.s(R.string.riva_record)
            }
            if (canRecord || !hasRecordPermission()) {
                setOnClickListener {
                    safeAction(I18n.s(R.string.s442)) {
                        when {
                            engineState.recording ->
                                RecordingService.stop(this@MainActivity)
                            !hasRecordPermission() ->
                                requestAudioPermissions()
                            else -> {
                                RecordingTrace.begin(this@MainActivity)
                                RecordingService.start(
                                    this@MainActivity,
                                    totalCompensationMs(),
                                )
                            }
                        }
                    }
                }
            }
        }
        card.addView(
            button,
            LinearLayout.LayoutParams(dp(76), dp(76)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )
        card.addView(spacer(8))
        val label = when {
            engineState.recording -> I18n.s(R.string.riva_stop)
            !hasRecordPermission() -> I18n.s(R.string.riva_permission_btn)
            engineState.selected == null -> I18n.s(R.string.riva_no_usb_pill)
            engineState.preparing -> I18n.s(R.string.s445)
            !engineState.routedVerified -> I18n.s(R.string.s446)
            engineState.secondEnabled &&
                !engineState.secondRoutedVerified ->
                I18n.s(R.string.s449)
            else -> I18n.s(R.string.riva_record)
        }
        card.addView(
            text(label, 13f, palette.muted, bold = true).apply {
                gravity = Gravity.CENTER
            },
        )
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        var chipCount = 0
        if (engineState.guideEnabled && engineState.guideReady) {
            chips.addView(chip(I18n.s(R.string.riva_guide_armed)) {
                goTab("guide")
            })
            chipCount += 1
        }
        if (engineState.monitorEnabled) {
            if (chipCount > 0) chips.addView(spacer(8).apply {
                layoutParams = LinearLayout.LayoutParams(dp(8), 1)
            })
            chips.addView(chip(I18n.s(R.string.riva_monitor_on)) {
                goTab("guide")
            })
            chipCount += 1
        }
        if (chipCount == 0 && !engineState.recording) {
            chips.addView(chip(I18n.s(R.string.riva_guide_open)) {
                goTab("guide")
            })
        }
        card.addView(spacer(10))
        card.addView(chips)
        if (engineState.recording) {
            card.addView(spacer(12))
            card.addView(
                bigButton(
                    I18n.s(R.string.riva_marker_add) + " · " +
                        I18n.s(
                            R.string.riva_marker_count,
                            engineState.markersMs.size,
                        ),
                    primary = false,
                ) {
                    AudioEngine.addMarker()
                },
            )
            if (engineState.markersMs.isNotEmpty()) {
                card.addView(spacer(6))
                card.addView(
                    text(
                        engineState.markersMs.joinToString("  ") {
                            formatDuration(it)
                        },
                        12.5f,
                        palette.muted,
                    ).apply { gravity = Gravity.CENTER },
                )
            }
        }
        if (!engineState.recording && engineState.serviceFailed &&
            engineState.routedVerified &&
            (!engineState.secondEnabled ||
                engineState.secondRoutedVerified)
        ) {
            card.addView(spacer(12))
            if (engineState.recordingIssue.isNotBlank()) {
                card.addView(
                    text(
                        engineState.recordingIssue,
                        13f,
                        red,
                        bold = true,
                    ),
                )
                card.addView(spacer(8))
            }
            card.addView(
                bigButton(I18n.s(R.string.s455), primary = false) {
                    RecordingTrace.begin(this)
                    RecordingTrace.mark(this, I18n.s(R.string.s456))
                    if (!AudioEngine.startRecording(
                            totalCompensationMs(),
                            direct = true,
                        )
                    ) {
                        render()
                    }
                },
            )
        }
        return card
    }

    private fun chip(label: String, action: () -> Unit): TextView =
        text("●  " + label, 12f, palette.muted, bold = true).apply {
            background = rounded(palette.track, 999)
            setPadding(dp(11), dp(5), dp(11), dp(5))
            minHeight = dp(48)
            gravity = Gravity.CENTER
            contentDescription = label
            setOnClickListener {
                safeAction(I18n.s(R.string.s334)) { action() }
            }
        }

    private fun choiceRow(
        options: List<Pair<String, Boolean>>,
        action: (Int) -> Unit,
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        for (chunk in options.withIndex().chunked(3)) {
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for ((index, option) in chunk) {
                val selected = option.second
                row.addView(
                    text(
                        option.first,
                        13f,
                        if (selected) palette.bgMid else palette.muted,
                        bold = true,
                    ).apply {
                        gravity = Gravity.CENTER
                        background = rounded(
                            if (selected) palette.text else palette.card,
                            999,
                            if (selected) {
                                palette.text
                            } else {
                                palette.cardStroke
                            },
                        )
                        setPadding(dp(14), dp(7), dp(14), dp(7))
                        minHeight = dp(48)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        contentDescription = option.first
                        setOnClickListener {
                            safeAction(I18n.s(R.string.s306)) {
                                action(index)
                            }
                        }
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (index % 3 > 0) setMargins(dp(6), 0, 0, 0)
                    },
                )
            }
            addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (chunk.first().index > 0) {
                        setMargins(0, dp(6), 0, 0)
                    }
                },
            )
        }
    }

    private fun switchLine(
        label: String,
        checked: Boolean,
        enabled: Boolean,
        action: (Boolean) -> Unit,
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(
            text(label, 14.5f, palette.text, bold = true),
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ),
        )
        addView(styledSwitch(checked, enabled, label, action))
    }

    private fun volumeSeek(
        percent: Int,
        description: String,
        action: (Int) -> Unit,
    ): SeekBar = SeekBar(this).apply {
        max = 100
        progress = percent
        contentDescription = description
        progressTintList = ColorStateList.valueOf(red)
        thumbTintList = ColorStateList.valueOf(red)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(
                seekBar: SeekBar?,
                progress: Int,
                fromUser: Boolean,
            ) {
                if (fromUser) action(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun returnCard(): View {
        val card = card()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        titles.addView(kicker(I18n.s(R.string.riva_monitor)))
        titles.addView(
            text(
                I18n.s(R.string.riva_monitor_sub),
                13.5f,
                palette.muted,
            ).apply { setPadding(0, dp(4), 0, 0) },
        )
        header.addView(
            titles,
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ),
        )
        header.addView(
            styledSwitch(
                checked = engineState.monitorEnabled,
                enabled = true,
                description = I18n.s(R.string.riva_monitor),
            ) { checked ->
                if (checked) {
                    AudioEngine.setMonitorEnabled(true)
                    if (hasRecordPermission()) {
                        RecordingService.startReturn(this@MainActivity)
                        runBootStage(I18n.s(R.string.s143)) {
                            AudioEngine.startMonitor()
                        }
                    } else {
                        requestAudioPermissions()
                    }
                } else {
                    RecordingService.stopReturn(this@MainActivity)
                }
            },
        )
        card.addView(header)
        card.addView(spacer(14))
        card.addView(text(I18n.s(R.string.riva_listen), 13.5f, palette.muted))
        card.addView(spacer(8))
        val listenOptions = mutableListOf(
            I18n.s(R.string.riva_track1) to (engineState.monitorSource == 1),
        )
        if (engineState.secondEnabled) {
            listenOptions.add(
                I18n.s(R.string.riva_track2_name) to
                    (engineState.monitorSource == 2),
            )
            listenOptions.add(
                I18n.s(R.string.riva_both) to
                    (engineState.monitorSource == 3),
            )
        }
        card.addView(
            choiceRow(listenOptions) { index ->
                AudioEngine.setMonitorSource(index + 1)
            },
        )
        card.addView(spacer(14))
        card.addView(text(I18n.s(R.string.riva_output), 13.5f, palette.muted))
        card.addView(spacer(8))
        val outputOptions = mutableListOf<Pair<String, Boolean>>()
        val outputKeys = mutableListOf<String>()
        outputOptions.add(
            I18n.s(R.string.riva_auto) to
                engineState.selectedOutputKey.isBlank(),
        )
        outputKeys.add("")
        for (output in engineState.outputs) {
            outputOptions.add(
                output.name to
                    (output.key == engineState.selectedOutputKey),
            )
            outputKeys.add(output.key)
        }
        card.addView(
            choiceRow(outputOptions) { index ->
                AudioEngine.selectOutput(outputKeys[index])
            },
        )
        card.addView(spacer(14))
        val volumeLabel = text(
            I18n.s(R.string.riva_monitor_vol) + " " +
                engineState.monitorVolumePercent + "%",
            13.5f,
            palette.muted,
        )
        card.addView(volumeLabel)
        card.addView(
            volumeSeek(
                engineState.monitorVolumePercent,
                I18n.s(R.string.riva_monitor_vol),
            ) { progress ->
                AudioEngine.setMonitorVolume(progress)
                volumeLabel.text = I18n.s(R.string.riva_monitor_vol) +
                    " " + progress + "%"
            },
        )
        card.addView(spacer(8))
        card.addView(
            text(
                I18n.s(R.string.riva_monitor_warn),
                13.5f,
                palette.muted,
            ),
        )
        val status = text(
            returnStatusLabel(),
            13f,
            if (engineState.monitorError.isNotBlank()) red else palette.muted,
        )
        returnStatusText = status
        card.addView(spacer(8))
        card.addView(status)
        return card
    }

    private fun guideCard(): View {
        val state = engineState
        val card = card()
        card.addView(kicker(I18n.s(R.string.riva_guide_title)))
        card.addView(
            text(
                I18n.s(R.string.riva_guide_sub),
                13.5f,
                palette.muted,
            ).apply { setPadding(0, dp(4), 0, 0) },
        )
        if (state.guideCountingDown) {
            val remaining = (
                (state.guideCountdownRemainingMs + 999L) / 1000L
                ).coerceIn(1L, 3L)
            card.addView(spacer(8))
            card.addView(
                text(remaining.toString(), 44f, red, bold = true).apply {
                    gravity = Gravity.CENTER
                },
            )
        }
        card.addView(spacer(12))
        val fileLabel = if (state.guideName.isBlank()) {
            I18n.s(R.string.riva_guide_choose)
        } else {
            state.guideName + " · " + formatDuration(state.guideDurationMs)
        }
        val buttons = mutableListOf<View>(
            bigButton(
                fileLabel,
                primary = false,
                enabled = !state.recording,
            ) {
                openGuidePicker()
            },
        )
        if (state.guideReady) {
            buttons.add(
                bigButton(
                    if (state.guidePlaying) {
                        I18n.s(R.string.riva_pause_btn)
                    } else {
                        I18n.s(R.string.riva_listen_btn)
                    },
                    primary = false,
                ) {
                    AudioEngine.toggleGuidePlayback()
                },
            )
        }
        card.addView(buttonRow(buttons))
        if (state.guideName.isNotBlank()) {
            val position = text(
                guidePositionLabel(),
                13f,
                palette.muted,
            )
            guidePositionText = position
            card.addView(spacer(8))
            card.addView(position)
        }
        card.addView(spacer(14))
        card.addView(
            switchLine(
                label = I18n.s(R.string.riva_guide_armed),
                checked = state.guideEnabled,
                enabled = state.guideReady && !state.recording,
            ) { checked ->
                AudioEngine.setGuideEnabled(checked)
            },
        )
        card.addView(spacer(12))
        card.addView(
            switchLine(
                label = I18n.s(R.string.riva_count),
                checked = state.guideCountdownEnabled,
                enabled = !state.recording,
            ) { checked ->
                AudioEngine.setGuideCountdown(checked)
            },
        )
        card.addView(spacer(12))
        card.addView(
            switchLine(
                label = I18n.s(R.string.riva_repeat),
                checked = state.guideRepeat,
                enabled = true,
            ) { checked ->
                AudioEngine.setGuideRepeat(checked)
            },
        )
        card.addView(spacer(14))
        val volumeLabel = text(
            I18n.s(R.string.riva_guide_vol) + " " +
                state.guideVolumePercent + "%",
            13.5f,
            palette.muted,
        )
        card.addView(volumeLabel)
        card.addView(
            volumeSeek(
                state.guideVolumePercent,
                I18n.s(R.string.riva_guide_vol),
            ) { progress ->
                AudioEngine.setGuideVolume(progress)
                volumeLabel.text = I18n.s(R.string.riva_guide_vol) +
                    " " + progress + "%"
            },
        )
        // Trecho em repetição: início e fim na posição atual.
        card.addView(spacer(16))
        card.addView(kicker(I18n.s(R.string.riva_loop_title)))
        card.addView(
            text(
                I18n.s(R.string.riva_loop_hint),
                13f,
                palette.muted,
            ).apply { setPadding(0, dp(4), 0, 0) },
        )
        card.addView(spacer(10))
        card.addView(
            buttonRow(
                listOf(
                    smallButton(
                        I18n.s(R.string.riva_loop_start) + ": " +
                            if (state.guideLoopStartMs >= 0L) {
                                formatDuration(state.guideLoopStartMs)
                            } else {
                                "--:--"
                            },
                    ) {
                        AudioEngine.markGuideLoopPoint(start = true)
                    },
                    smallButton(
                        I18n.s(R.string.riva_loop_end) + ": " +
                            if (state.guideLoopEndMs >= 0L) {
                                formatDuration(state.guideLoopEndMs)
                            } else {
                                "--:--"
                            },
                    ) {
                        AudioEngine.markGuideLoopPoint(start = false)
                    },
                ),
            ),
        )
        card.addView(spacer(10))
        card.addView(
            switchLine(
                label = I18n.s(R.string.riva_loop_on) + " · " +
                    I18n.s(R.string.riva_loop_rounds, state.guideLoopRounds),
                checked = state.guideLoopEnabled,
                enabled = state.guideLoopStartMs >= 0L &&
                    state.guideLoopEndMs > state.guideLoopStartMs,
            ) { checked ->
                AudioEngine.setGuideLoopEnabled(checked)
            },
        )
        if (state.guideLoopStartMs >= 0L || state.guideLoopEndMs >= 0L) {
            card.addView(spacer(8))
            card.addView(
                smallButton(I18n.s(R.string.riva_loop_clear)) {
                    AudioEngine.clearGuideLoop()
                },
            )
        }
        // Metrônomo: junto com a guia ou sozinho, fora do WAV.
        card.addView(spacer(16))
        card.addView(kicker(I18n.s(R.string.riva_metronome)))
        card.addView(
            text(
                I18n.s(R.string.riva_metronome_hint),
                13f,
                palette.muted,
            ).apply { setPadding(0, dp(4), 0, 0) },
        )
        card.addView(spacer(10))
        card.addView(
            switchLine(
                label = I18n.s(R.string.riva_metronome),
                checked = state.metronomeEnabled,
                enabled = true,
            ) { checked ->
                AudioEngine.setMetronomeEnabled(checked)
            },
        )
        val bpmLabel = text(
            I18n.s(R.string.riva_bpm, state.metronomeBpm),
            13.5f,
            palette.muted,
        )
        card.addView(spacer(10))
        card.addView(bpmLabel)
        card.addView(
            SeekBar(this).apply {
                max = 210
                progress = (state.metronomeBpm - 30).coerceIn(0, 210)
                contentDescription = I18n.s(R.string.riva_metronome)
                progressTintList = ColorStateList.valueOf(red)
                thumbTintList = ColorStateList.valueOf(red)
                setOnSeekBarChangeListener(
                    object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(
                            seekBar: SeekBar?,
                            progress: Int,
                            fromUser: Boolean,
                        ) {
                            if (fromUser) {
                                bpmLabel.text = I18n.s(
                                    R.string.riva_bpm,
                                    progress + 30,
                                )
                                AudioEngine.setMetronomeBpm(progress + 30)
                            }
                        }

                        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                        override fun onStopTrackingTouch(seekBar: SeekBar?) {
                            render()
                        }
                    },
                )
            },
        )
        card.addView(spacer(8))
        card.addView(
            text(
                I18n.s(R.string.riva_beats),
                13.5f,
                palette.muted,
            ),
        )
        card.addView(spacer(6))
        val signatures = listOf(2 to 4, 3 to 4, 4 to 4, 6 to 8)
        card.addView(
            choiceRow(
                signatures.map { (beats, unit) ->
                    (beats.toString() + "/" + unit) to
                        (state.metronomeBeats == beats &&
                            state.metronomeBeatUnit == unit)
                },
            ) { index ->
                val (beats, unit) = signatures[index]
                AudioEngine.setMetronomeSignature(beats, unit)
            },
        )
        card.addView(spacer(10))
        val metroVolumeLabel = text(
            I18n.s(R.string.riva_metronome_vol) + " " +
                state.metronomeVolumePercent + "%",
            13.5f,
            palette.muted,
        )
        card.addView(metroVolumeLabel)
        card.addView(
            volumeSeek(
                state.metronomeVolumePercent,
                I18n.s(R.string.riva_metronome_vol),
            ) { progress ->
                AudioEngine.setMetronomeVolume(progress)
                metroVolumeLabel.text =
                    I18n.s(R.string.riva_metronome_vol) + " " + progress + "%"
            },
        )
        card.addView(spacer(8))
        card.addView(
            smallButton(
                I18n.s(R.string.riva_metronome_alone),
                primary = state.metronomeSolo,
            ) {
                AudioEngine.setMetronomeSolo(!state.metronomeSolo)
            },
        )
        val status = text(
            guideStatusLabel(),
            13f,
            if (state.guideError.isNotBlank()) red else palette.muted,
        )
        guideStatusText = status
        card.addView(spacer(8))
        card.addView(status)
        if (state.guideName.isNotBlank() && !state.recording) {
            card.addView(spacer(8))
            card.addView(
                smallButton(I18n.s(R.string.s516)) {
                    AudioEngine.clearGuide()
                },
            )
        }
        return card
    }


    private fun recordingSummary(recording: RecordingStore.Recording): String {
        val channelsLabel = if (recording.channels == 2) I18n.s(R.string.s431) else I18n.s(R.string.s432)
        val duration = if (recording.durationMs < 10000L) {
            String.format(
                Locale("pt", "BR"),
                "%.1f s",
                recording.durationMs / 1000.0,
            )
        } else {
            formatDuration(recording.durationMs)
        }
        val trackLabel = when (recording.trackNumber) {
            1 -> I18n.s(R.string.s529)
            2 -> I18n.s(R.string.s530)
            else -> ""
        }
        return trackLabel + formatDate(recording.modifiedAt) + " · " +
            duration + " · " +
            formatSize(recording.sizeBytes) + " · " + channelsLabel +
            " · " + recording.sampleRate + I18n.s(R.string.s531)
    }

    private fun recordingButtons(
        recording: RecordingStore.Recording,
    ): View = buttonRow(
        listOf(
            smallButton(
                if (playerPath == recording.file.absolutePath &&
                    playerPlaying
                ) {
                    I18n.s(R.string.s532)
                } else {
                    I18n.s(R.string.s533)
                },
                primary = true,
            ) {
                if (playerPath == recording.file.absolutePath) {
                    togglePlayer()
                    render()
                } else {
                    openPlayer(recording)
                }
            },
            smallButton(I18n.s(R.string.s534)) { shareRecording(recording) },
            smallButton(I18n.s(R.string.s535)) { confirmDelete(recording) },
        ),
    )


    private fun latencyCard(compact: Boolean): View {
        val card = card()
        card.addView(kicker(I18n.s(R.string.riva_cal)))
        card.addView(
            text(
                I18n.s(R.string.riva_cal_sub),
                13.5f,
                palette.muted,
            ).apply { setPadding(0, dp(4), 0, 0) },
        )
        card.addView(spacer(12))
        val adjustRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        adjustRow.addView(
            bigButton("-10 ms", primary = false) {
                manualAdjustmentMs =
                    (manualAdjustmentMs - 10).coerceAtLeast(-500)
                prefs.edit()
                    .putInt("ajuste_manual_ms", manualAdjustmentMs)
                    .apply()
                render()
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        adjustRow.addView(
            text(
                totalCompensationMs().toString() + " ms",
                15f,
                palette.text,
                bold = true,
            ).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ),
        )
        adjustRow.addView(
            bigButton("+10 ms", primary = false) {
                manualAdjustmentMs =
                    (manualAdjustmentMs + 10).coerceAtMost(500)
                prefs.edit()
                    .putInt("ajuste_manual_ms", manualAdjustmentMs)
                    .apply()
                render()
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        card.addView(adjustRow)
        card.addView(spacer(12))
        val measured = engineState.calibrationMs
        val measuredText = if (measured == null) {
            I18n.s(R.string.s542)
        } else {
            String.format(
                Locale("pt", "BR"),
                I18n.s(R.string.s543),
                measured,
            )
        }
        card.addView(text(measuredText, 16f, palette.text, bold = true))
        card.addView(spacer(5))
        card.addView(
            text(
                I18n.s(R.string.s544) + manualAdjustmentMs + I18n.s(R.string.s545) +
                    I18n.s(R.string.s546) +
                    totalCompensationMs() + I18n.s(R.string.s547),
                13f,
                palette.subText,
            ),
        )
        if (engineState.calibrationMessage.isNotBlank()) {
            card.addView(spacer(7))
            card.addView(
                text(engineState.calibrationMessage, 13f, palette.muted),
            )
        }
        card.addView(spacer(12))
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        switchRow.addView(
            text(
                I18n.s(R.string.s548),
                14f,
                palette.text,
                bold = true,
            ),
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ),
        )
        val toggle = Switch(this).apply {
            isChecked = compensationEnabled
            contentDescription = I18n.s(R.string.s549)
            thumbTintList = ColorStateList.valueOf(
                if (compensationEnabled) red else palette.muted,
            )
            trackTintList = ColorStateList.valueOf(
                if (compensationEnabled) {
                    Color.argb(110, 230, 57, 70)
                } else {
                    Color.argb(70, 160, 160, 160)
                },
            )
            setOnCheckedChangeListener { _, checked ->
                compensationEnabled = checked
                prefs.edit().putBoolean("compensacao_ligada", checked).apply()
                render()
            }
        }
        switchRow.addView(toggle)
        card.addView(switchRow)
        card.addView(spacer(10))
        card.addView(
            buttonRow(
                listOf(
                    smallButton(
                        if (engineState.calibrating) {
                            I18n.s(R.string.s550)
                        } else {
                            I18n.s(R.string.s551)
                        },
                        primary = true,
                        enabled = !engineState.calibrating &&
                            !engineState.recording,
                    ) {
                        if (!hasRecordPermission()) {
                            requestAudioPermissions()
                        } else {
                            if (!engineState.monitoring) {
                                runBootStage(I18n.s(R.string.s143)) { AudioEngine.startMonitor() }
                                Toast.makeText(
                                    this,
                                    I18n.s(R.string.s552) +
                                        I18n.s(R.string.s553),
                                    Toast.LENGTH_LONG,
                                ).show()
                            } else {
                                AudioEngine.startCalibration()
                            }
                        }
                    },
                    smallButton(if (calibrationOpen) I18n.s(R.string.s554) else I18n.s(R.string.s555)) {
                        calibrationOpen = !calibrationOpen
                        render()
                    },
                ),
            ),
        )
        if (calibrationOpen || !compact) {
            card.addView(spacer(14))
            card.addView(
                text(
                    I18n.s(R.string.s556) +
                        I18n.s(R.string.s557) +
                        I18n.s(R.string.s558) +
                        I18n.s(R.string.s559) +
                        I18n.s(R.string.s560) +
                        I18n.s(R.string.s561) +
                        I18n.s(R.string.s562),
                    13f,
                    palette.subText,
                ),
            )
            card.addView(spacer(12))
            val manualLabel = text(
                I18n.s(R.string.s544) + manualAdjustmentMs + I18n.s(R.string.s563),
                14f,
                palette.text,
                bold = true,
            )
            card.addView(manualLabel)
            val seek = SeekBar(this).apply {
                max = 1000
                progress = manualAdjustmentMs + 500
                contentDescription = I18n.s(R.string.s564)
                progressTintList = ColorStateList.valueOf(red)
                thumbTintList = ColorStateList.valueOf(red)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(
                        seekBar: SeekBar?,
                        progress: Int,
                        fromUser: Boolean,
                    ) {
                        if (fromUser) {
                            manualAdjustmentMs = progress - 500
                            manualLabel.text =
                                I18n.s(R.string.s544) + manualAdjustmentMs + I18n.s(R.string.s563)
                        }
                    }

                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}

                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        prefs.edit()
                            .putInt("ajuste_manual_ms", manualAdjustmentMs)
                            .apply()
                        render()
                    }
                })
            }
            card.addView(seek)
            card.addView(
                buttonRow(
                    listOf(
                        smallButton(I18n.s(R.string.s565)) {
                            manualAdjustmentMs =
                                (manualAdjustmentMs - 10).coerceAtLeast(-500)
                            prefs.edit()
                                .putInt("ajuste_manual_ms", manualAdjustmentMs)
                                .apply()
                            render()
                        },
                        smallButton(I18n.s(R.string.s566)) {
                            manualAdjustmentMs = 0
                            prefs.edit()
                                .putInt("ajuste_manual_ms", 0)
                                .apply()
                            render()
                        },
                        smallButton(I18n.s(R.string.s567)) {
                            manualAdjustmentMs =
                                (manualAdjustmentMs + 10).coerceAtMost(500)
                            prefs.edit()
                                .putInt("ajuste_manual_ms", manualAdjustmentMs)
                                .apply()
                            render()
                        },
                    ),
                ),
            )
        }
        return card
    }

    private fun sessionTitle(millis: Long): String {
        val now = java.util.Calendar.getInstance()
        val then = java.util.Calendar.getInstance().apply {
            timeInMillis = millis
        }
        val time = SimpleDateFormat("HH:mm", Locale.getDefault())
            .format(Date(millis))
        return when {
            now.get(java.util.Calendar.YEAR) ==
                then.get(java.util.Calendar.YEAR) &&
                now.get(java.util.Calendar.DAY_OF_YEAR) ==
                then.get(java.util.Calendar.DAY_OF_YEAR) ->
                I18n.s(R.string.riva_today) + ", " + time
            now.get(java.util.Calendar.YEAR) ==
                then.get(java.util.Calendar.YEAR) &&
                now.get(java.util.Calendar.DAY_OF_YEAR) ==
                then.get(java.util.Calendar.DAY_OF_YEAR) + 1 ->
                I18n.s(R.string.riva_yesterday) + ", " + time
            else -> formatDate(millis)
        }
    }

    // O6: biblioteca lê em segundo plano e mostra o cache. A
    // tela nunca espera disco na thread principal ao renderizar.
    private fun refreshLibraryAsync() {
        if (libraryLoading) return
        libraryLoading = true
        Thread({
            val loaded = try {
                RecordingStore.list(applicationContext)
            } catch (_: Throwable) {
                emptyList()
            }
            runOnUiThread {
                libraryLoading = false
                if (activityDestroyed || isFinishing) {
                    return@runOnUiThread
                }
                val changed = loaded != libraryRecordings
                libraryRecordings = loaded
                if (changed && tab == "lib") render()
            }
        }, "riva-biblioteca").start()
    }

    private fun libraryTab(column: LinearLayout) {
        val recordings = libraryRecordings
        if (recordings == null) {
            refreshLibraryAsync()
            val card = card()
            card.setPadding(dp(16), dp(26), dp(16), dp(26))
            card.addView(
                text(
                    I18n.s(R.string.riva_loading_lib),
                    15f,
                    palette.text,
                    bold = true,
                ).apply { gravity = Gravity.CENTER },
            )
            column.addView(card)
            return
        }
        if (recordings.isEmpty()) {
            val card = card()
            card.setPadding(dp(16), dp(26), dp(16), dp(26))
            card.addView(
                text(
                    I18n.s(R.string.riva_empty_lib),
                    15f,
                    palette.text,
                    bold = true,
                ).apply { gravity = Gravity.CENTER },
            )
            card.addView(spacer(4))
            card.addView(
                text(
                    I18n.s(R.string.riva_empty_lib_sub),
                    13.5f,
                    palette.muted,
                ).apply { gravity = Gravity.CENTER },
            )
            column.addView(card)
            return
        }
        val groups = mutableListOf<List<RecordingStore.Recording>>()
        val seenSessions = mutableSetOf<String>()
        for (recording in recordings) {
            if (recording.trackNumber > 0) {
                if (recording.sessionKey in seenSessions) continue
                seenSessions.add(recording.sessionKey)
                groups.add(
                    recordings.filter {
                        it.sessionKey == recording.sessionKey &&
                            it.trackNumber > 0
                    }.sortedBy { it.trackNumber },
                )
            } else {
                groups.add(listOf(recording))
            }
        }
        if (wide()) {
            var index = 0
            while (index < groups.size) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                }
                row.addView(
                    recordingGroupCard(groups[index]),
                    LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f,
                    ).apply { setMargins(0, 0, dp(7), 0) },
                )
                if (index + 1 < groups.size) {
                    row.addView(
                        recordingGroupCard(groups[index + 1]),
                        LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f,
                        ).apply { setMargins(dp(7), 0, 0, 0) },
                    )
                } else {
                    row.addView(
                        View(this),
                        LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f,
                        ).apply { setMargins(dp(7), 0, 0, 0) },
                    )
                }
                column.addView(row)
                index += 2
            }
        } else {
            for (group in groups) {
                column.addView(recordingGroupCard(group))
            }
        }
    }

    private fun recordingGroupCard(
        group: List<RecordingStore.Recording>,
    ): View {
        val card = card()
        card.addView(
            text(
                sessionTitle(group.first().modifiedAt),
                15f,
                palette.text,
                bold = true,
            ),
        )
        for (recording in group) {
            card.addView(trackView(recording))
        }
        val track2 = group.firstOrNull { it.trackNumber == 2 }
        if (track2 != null && group.size > 1) {
            card.addView(alignmentView(track2))
        }
        return card
    }

    /** Ajuste fino da faixa 2: passos de 1, 10 e 100 ms, valor
     * visível, prévia ouvindo a faixa 2 e exportação de cópia
     * alinhada sem mexer nos originais. */
    private fun alignmentView(track2: RecordingStore.Recording): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(4))
        }
        val key = track2.file.absolutePath
        val offset = alignOffsets[key] ?: 0L
        wrap.addView(
            text(
                I18n.s(R.string.riva_align_title),
                14f,
                palette.text,
                bold = true,
            ),
        )
        wrap.addView(
            text(
                I18n.s(R.string.riva_align_hint),
                12.5f,
                palette.muted,
            ).apply { setPadding(0, dp(4), 0, 0) },
        )
        wrap.addView(spacer(8))
        wrap.addView(
            text(
                I18n.s(R.string.riva_align_value, offset.toInt()),
                15f,
                palette.text,
                bold = true,
            ).apply { gravity = Gravity.CENTER },
        )
        wrap.addView(spacer(8))
        val steps = listOf(-100L, -10L, -1L, 1L, 10L, 100L)
        var stepIndex = 0
        while (stepIndex < steps.size) {
            val rowSteps = steps.subList(stepIndex, stepIndex + 3)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (step in rowSteps) {
                val label = (if (step > 0L) "+" else "") + step + " ms"
                row.addView(
                    smallButton(label) {
                        alignOffsets[key] =
                            ((alignOffsets[key] ?: 0L) + step)
                                .coerceIn(-5000L, 5000L)
                        render()
                    },
                    LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f,
                    ).apply { setMargins(0, dp(4), dp(6), 0) },
                )
            }
            wrap.addView(row)
            stepIndex += 3
        }
        wrap.addView(spacer(10))
        wrap.addView(
            buttonRow(
                listOf(
                    smallButton(I18n.s(R.string.riva_align_preview)) {
                        if (playerPath == key) {
                            togglePlayer()
                            render()
                        } else {
                            openPlayer(track2)
                        }
                    },
                    smallButton(
                        I18n.s(R.string.riva_align_export),
                        primary = true,
                    ) {
                        exportAligned(track2, offset)
                    },
                ),
            ),
        )
        return wrap
    }

    private fun exportAligned(
        track2: RecordingStore.Recording,
        offsetMs: Long,
    ) {
        Thread({
            val exported = RecordingStore.exportAligned(track2, offsetMs)
            runOnUiThread {
                if (activityDestroyed || isFinishing) {
                    return@runOnUiThread
                }
                Toast.makeText(
                    this,
                    if (exported != null) {
                        I18n.s(R.string.riva_align_done)
                    } else {
                        I18n.s(R.string.riva_align_fail)
                    },
                    Toast.LENGTH_LONG,
                ).show()
                if (exported != null) {
                    libraryRecordings = null
                    refreshLibraryAsync()
                    render()
                }
            }
        }, "riva-alinhar").start()
    }

    private fun trackView(recording: RecordingStore.Recording): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(4))
        }
        val divider = View(this).apply {
            setBackgroundColor(palette.cardStroke)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1),
            ).apply { setMargins(0, 0, 0, dp(12)) }
        }
        wrap.addView(divider)
        val isCurrent = playerPath == recording.file.absolutePath
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val play = text(
            if (isCurrent && playerPlaying) "❚❚" else "▶",
            14f,
            palette.text,
            bold = true,
        ).apply {
            gravity = Gravity.CENTER
            background = rounded(palette.track, 999)
            contentDescription = if (isCurrent && playerPlaying) {
                I18n.s(R.string.riva_pause_btn)
            } else {
                I18n.s(R.string.riva_listen_btn)
            }
            setOnClickListener {
                safeAction(I18n.s(R.string.s578)) {
                    if (isCurrent) {
                        togglePlayer()
                        render()
                    } else {
                        openPlayer(recording)
                    }
                }
            }
        }
        row.addView(
            play,
            LinearLayout.LayoutParams(dp(48), dp(48)),
        )
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        val trackLabel = when (recording.trackNumber) {
            1 -> I18n.s(R.string.riva_track1)
            2 -> I18n.s(R.string.riva_track2_name)
            else -> I18n.s(R.string.riva_track1)
        }
        labels.addView(text(trackLabel, 14f, palette.text, bold = true))
        labels.addView(
            text(
                formatDuration(recording.durationMs) + " · WAV · " +
                    formatSize(recording.sizeBytes),
                12.5f,
                palette.muted,
            ),
        )
        row.addView(
            labels,
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ),
        )
        row.addView(
            text(I18n.s(R.string.riva_share), 13f, palette.muted, bold = true)
                .apply {
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    minHeight = dp(48)
                    gravity = Gravity.CENTER
                    contentDescription = I18n.s(R.string.riva_share)
                    setOnClickListener {
                        safeAction(I18n.s(R.string.s583)) {
                            shareRecording(recording)
                        }
                    }
                },
        )
        val armed = recording.file.absolutePath in deleteArmed
        row.addView(
            text(
                if (armed) {
                    I18n.s(R.string.riva_confirm)
                } else {
                    I18n.s(R.string.riva_delete)
                },
                13f,
                if (armed) red else palette.muted,
                bold = true,
            ).apply {
                setPadding(dp(8), dp(8), dp(8), dp(8))
                contentDescription = I18n.s(R.string.riva_delete)
                setOnClickListener {
                    safeAction(I18n.s(R.string.s585)) {
                        if (armed) {
                            deleteArmed.remove(recording.file.absolutePath)
                            if (isCurrent) stopPlayer(releaseOnly = false)
                            RecordingStore.deleteWithPeaks(recording.file)
                            libraryRecordings = null
                            refreshLibraryAsync()
                            render()
                        } else {
                            deleteArmed.add(recording.file.absolutePath)
                            render()
                            playerHandler.postDelayed({
                                if (deleteArmed.remove(
                                        recording.file.absolutePath,
                                    )
                                ) {
                                    render()
                                }
                            }, 2500L)
                        }
                    }
                }
            },
        )
        wrap.addView(row)
        val peaks = RecordingStore.readPeaks(recording.file)
        if (peaks.isEmpty()) {
            wrap.addView(spacer(8))
            wrap.addView(
                text(
                    I18n.s(R.string.riva_no_wave),
                    12.5f,
                    palette.muted,
                ),
            )
            val seek = SeekBar(this).apply {
                max = recording.durationMs.toInt().coerceAtLeast(1)
                progress = 0
                contentDescription = I18n.s(R.string.s580)
                progressTintList = ColorStateList.valueOf(red)
                thumbTintList = ColorStateList.valueOf(red)
                setOnSeekBarChangeListener(
                    object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(
                            seekBar: SeekBar?,
                            progress: Int,
                            fromUser: Boolean,
                        ) {
                            if (fromUser) {
                                seekPlayer(recording, progress.toLong())
                            }
                        }

                        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                        override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                    },
                )
            }
            if (isCurrent) playerSeek = seek
            wrap.addView(seek)
        } else {
            val wave = WaveView(48, red).apply {
                this.peaks = peaks
                progress = 0f
                onSeek = { fraction ->
                    seekPlayer(
                        recording,
                        (fraction * recording.durationMs).toLong(),
                    )
                }
            }
            libraryWaves[recording.file.absolutePath] = wave
            wrap.addView(spacer(8))
            wrap.addView(
                wave,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(48),
                ),
            )
        }
        val markers = RecordingStore.readMarkers(recording.file)
        if (markers.isNotEmpty() && recording.durationMs > 0L) {
            libraryWaves[recording.file.absolutePath]?.let { wave ->
                wave.markerFractions = markers.map {
                    it.toFloat() / recording.durationMs.toFloat()
                }
            }
            wrap.addView(spacer(8))
            wrap.addView(
                text(
                    I18n.s(R.string.riva_markers),
                    12.5f,
                    palette.muted,
                    bold = true,
                ),
            )
            var markerIndex = 0
            while (markerIndex < markers.size) {
                val rowMarkers = markers.subList(
                    markerIndex,
                    minOf(markerIndex + 4, markers.size),
                )
                val markerRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                for (markerMs in rowMarkers) {
                    markerRow.addView(
                        smallButton(formatDuration(markerMs)) {
                            seekPlayer(recording, markerMs)
                        },
                        LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f,
                        ).apply { setMargins(0, dp(4), dp(6), 0) },
                    )
                }
                wrap.addView(markerRow)
                markerIndex += 4
            }
        }
        if (isCurrent) {
            val time = text("", 12.5f, palette.muted)
            playerTime = time
            wrap.addView(time)
            if (playerPlaying) schedulePlayerUpdates()
        }
        return wrap
    }

    private fun seekPlayer(
        recording: RecordingStore.Recording,
        positionMs: Long,
    ) {
        if (playerPath != recording.file.absolutePath || player == null) {
            openPlayer(recording)
        }
        try {
            player?.seekTo(
                positionMs.coerceIn(0L, recording.durationMs).toInt(),
            )
            if (!playerPlaying) {
                player?.start()
                playerPlaying = true
                schedulePlayerUpdates()
            }
        } catch (_: Exception) {
        }
        updatePlayerDynamic()
        render()
    }

    private fun openPlayer(recording: RecordingStore.Recording) {
        AudioEngine.pauseGuidePreview()
        stopPlayer(releaseOnly = true)
        playerPath = recording.file.absolutePath
        try {
            player = MediaPlayer().apply {
                setDataSource(recording.file.absolutePath)
                setOnCompletionListener {
                    playerPlaying = false
                    updatePlayerDynamic()
                    render()
                }
                prepare()
                start()
            }
            playerPlaying = true
        } catch (e: Exception) {
            playerPlaying = false
            Toast.makeText(
                this,
                I18n.s(R.string.s578) +
                    (e.message ?: I18n.s(R.string.s097)) + ".",
                Toast.LENGTH_LONG,
            ).show()
        }
        if (tab != "lib") {
            tabHistory.add(tab)
            tab = "lib"
            afterTabChange()
        }
        render()
        schedulePlayerUpdates()
    }

    private fun togglePlayer() {
        val current = player ?: return
        try {
            if (playerPlaying) {
                current.pause()
                playerPlaying = false
            } else {
                current.start()
                playerPlaying = true
                schedulePlayerUpdates()
            }
        } catch (_: Exception) {
            playerPlaying = false
        }
        updatePlayerDynamic()
    }

    private fun stopPlayer(releaseOnly: Boolean) {
        playerHandler.removeCallbacksAndMessages(null)
        try {
            player?.stop()
        } catch (_: Exception) {
        }
        try {
            player?.release()
        } catch (_: Exception) {
        }
        player = null
        playerPlaying = false
        if (!releaseOnly) playerPath = ""
    }

    private fun schedulePlayerUpdates() {
        playerHandler.removeCallbacksAndMessages(null)
        val runnable = object : Runnable {
            override fun run() {
                updatePlayerDynamic()
                if (playerPlaying) {
                    playerHandler.postDelayed(this, 250L)
                }
            }
        }
        playerHandler.post(runnable)
    }

    private fun updatePlayerDynamic() {
        val current = player ?: return
        try {
            val duration = current.duration.coerceAtLeast(1)
            val position = current.currentPosition.coerceIn(0, duration)
            playerSeek?.let { seek ->
                if (!seek.isPressed) {
                    seek.max = duration
                    seek.progress = position
                }
            }
            playerTime?.text = formatDuration(position.toLong()) + I18n.s(R.string.s376) +
                formatDuration(duration.toLong())
            playerButton?.text = if (playerPlaying) I18n.s(R.string.s532) else I18n.s(R.string.s533)
            libraryWaves[playerPath]?.let { wave ->
                wave.progress = position.toFloat() / duration.toFloat()
                wave.invalidate()
            }
        } catch (_: Exception) {
        }
    }

    private fun shareRecording(recording: RecordingStore.Recording) {
        try {
            val uri = Uri.parse(
                "content://" + packageName + ".fileprovider/" +
                    RecordingStore.shareUriName(recording.file),
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/x-wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(contentResolver, recording.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, I18n.s(R.string.s583)))
        } catch (e: Exception) {
            Toast.makeText(
                this,
                I18n.s(R.string.s584) +
                    (e.message ?: I18n.s(R.string.s097)) + ".",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun confirmDelete(recording: RecordingStore.Recording) {
        AlertDialog.Builder(this)
            .setTitle(I18n.s(R.string.s585))
            .setMessage(
                I18n.s(R.string.s586) + recording.name + I18n.s(R.string.s587) +
                    I18n.s(R.string.s588),
            )
            .setNegativeButton(I18n.s(R.string.s589), null)
            .setPositiveButton(I18n.s(R.string.s535)) { _, _ ->
                if (playerPath == recording.file.absolutePath) {
                    stopPlayer(releaseOnly = false)
                }
                libraryRecordings = null
                if (RecordingStore.deleteWithPeaks(recording.file)) {
                    Toast.makeText(
                        this,
                        I18n.s(R.string.s590),
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    Toast.makeText(
                        this,
                        I18n.s(R.string.s591),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                render()
            }
            .show()
    }

    private fun settingsTab(column: LinearLayout) {
        val left = columnOf(appearanceCard(), latencyCard(compact = false))
        val right = columnOf(
            micDiagnosticCard(),
            updateCard(),
            kofiCard(),
            diagnosticCard(),
        )
        column.addView(twoColumns(left, right))
    }

    private fun appearanceCard(): View {
        val card = card()
        card.addView(kicker(I18n.s(R.string.riva_theme)))
        card.addView(spacer(10))
        card.addView(
            choiceRow(
                listOf(
                    I18n.s(R.string.s602) to (themeMode == ThemeMode.CLARO),
                    I18n.s(R.string.s603) to (themeMode == ThemeMode.ESCURO),
                    I18n.s(R.string.s604) to (themeMode == ThemeMode.OLED),
                ),
            ) { index ->
                val mode = listOf(
                    ThemeMode.CLARO,
                    ThemeMode.ESCURO,
                    ThemeMode.OLED,
                )[index]
                val stored = listOf("claro", "escuro", "oled")[index]
                if (themeMode != mode) {
                    themeMode = mode
                    prefs.edit().putString("tema", stored).apply()
                    render()
                }
            },
        )
        card.addView(spacer(18))
        card.addView(kicker(I18n.s(R.string.riva_lang)))
        card.addView(spacer(10))
        val languageChoice = I18n.stored(this)
        val sessionActive = engineState.recording ||
            engineState.monitorEnabled || engineState.guidePlaying
        val languages = listOf(
            I18n.SYSTEM to I18n.s(R.string.language_system),
            "pt" to "Português",
            "en" to "English",
            "es" to "Español",
        )
        card.addView(
            choiceRow(
                languages.map { it.second to (languageChoice == it.first) },
            ) { index ->
                val stored = languages[index].first
                if (languageChoice != stored) {
                    prefs.edit().putString(I18n.PREF, stored).apply()
                    if (sessionActive) {
                        Toast.makeText(
                            this,
                            I18n.s(R.string.language_applies_reopen),
                            Toast.LENGTH_LONG,
                        ).show()
                        render()
                    } else {
                        I18n.refresh(this)
                        recreate()
                    }
                }
            },
        )
        if (sessionActive) {
            card.addView(spacer(8))
            card.addView(
                text(
                    I18n.s(R.string.language_applies_reopen),
                    12.5f,
                    palette.muted,
                ),
            )
        }
        return card
    }

    private fun updateBanner(): View? {
        val release = updateRelease ?: return null
        if (!UpdateChecker.isNewer(BuildConfig.VERSION_NAME, release.version)) {
            return null
        }
        if (tab == "set") return null
        val card = card()
        card.addView(kicker(I18n.s(R.string.riva_update)))
        card.addView(spacer(7))
        card.addView(
            text(
                I18n.s(R.string.s606) + release.version + I18n.s(R.string.s607),
                16f,
                palette.text,
                bold = true,
            ),
        )
        if (updateStatus.isNotBlank() || updateDownloading) {
            card.addView(spacer(8))
            val status = text(updateStatus, 13f, palette.subText, bold = true)
            updateStatusText = status
            card.addView(status)
        }
        if (updateDownloading) {
            card.addView(spacer(8))
            val bar = ProgressBar(
                this,
                null,
                android.R.attr.progressBarStyleHorizontal,
            ).apply {
                max = 100
                progressTintList = ColorStateList.valueOf(red)
                indeterminateTintList = ColorStateList.valueOf(red)
            }
            updateProgressBar = bar
            card.addView(bar)
        }
        card.addView(spacer(10))
        card.addView(
            buttonRow(
                listOf(
                    smallButton(
                        if (updateDownloading) {
                            I18n.s(R.string.s616)
                        } else {
                            I18n.s(R.string.s608)
                        },
                        primary = true,
                        enabled = !updateDownloading,
                    ) {
                        downloadAndInstall(release)
                    },
                    smallButton(I18n.s(R.string.s609)) { goTab("set") },
                ),
            ),
        )
        return card
    }

    private fun updateCard(): View {
        val card = card()
        card.addView(kicker(I18n.s(R.string.riva_update)))
        card.addView(spacer(8))
        card.addView(
            text(
                I18n.s(R.string.riva_version, BuildConfig.VERSION_NAME),
                13.5f,
                palette.text,
                bold = true,
            ),
        )
        card.addView(spacer(5))
        card.addView(
            text(
                I18n.s(R.string.s610) +
                    I18n.s(R.string.s611) +
                    I18n.s(R.string.s612) +
                    I18n.s(R.string.s613),
                13f,
                palette.subText,
            ),
        )
        val release = updateRelease
        if (release != null &&
            UpdateChecker.isNewer(BuildConfig.VERSION_NAME, release.version)
        ) {
            card.addView(spacer(10))
            card.addView(
                text(
                    I18n.s(R.string.s614) + release.version + ".",
                    14f,
                    palette.text,
                    bold = true,
                ),
            )
            release.notes?.take(600)?.takeIf { it.isNotBlank() }?.let { notes ->
                card.addView(spacer(5))
                card.addView(text(notes, 13f, palette.muted))
            }
        }
        if (updateStatus.isNotBlank() || updateDownloading) {
            card.addView(spacer(10))
            val status = text(updateStatus, 13f, palette.subText, bold = true)
            updateStatusText = status
            card.addView(status)
        }
        if (updateDownloading) {
            card.addView(spacer(10))
            val bar = ProgressBar(
                this,
                null,
                android.R.attr.progressBarStyleHorizontal,
            ).apply {
                max = 100
                progressTintList = ColorStateList.valueOf(red)
                indeterminateTintList = ColorStateList.valueOf(red)
            }
            updateProgressBar = bar
            card.addView(bar)
        }
        card.addView(spacer(12))
        val buttonLabel = when {
            updateChecking -> I18n.s(R.string.s615)
            updateDownloading -> I18n.s(R.string.s616)
            release != null &&
                UpdateChecker.isNewer(BuildConfig.VERSION_NAME, release.version) ->
                I18n.s(R.string.s617) + release.version
            updateStatus.startsWith(I18n.s(R.string.s618)) ||
                updateStatus.startsWith(I18n.s(R.string.s619)) -> I18n.s(R.string.s620)
            else -> I18n.s(R.string.s621)
        }
        card.addView(
            bigButton(
                buttonLabel,
                primary = release != null &&
                    UpdateChecker.isNewer(
                        BuildConfig.VERSION_NAME,
                        release.version,
                    ),
                enabled = !updateChecking && !updateDownloading,
            ) {
                val current = updateRelease
                if (current != null &&
                    UpdateChecker.isNewer(
                        BuildConfig.VERSION_NAME,
                        current.version,
                    )
                ) {
                    downloadAndInstall(current)
                } else {
                    checkUpdate(manual = true)
                }
            },
        )
        return card
    }

    private fun kofiCard(): View {
        val card = card()
        card.addView(kicker(I18n.s(R.string.riva_support)))
        card.addView(spacer(8))
        card.addView(
            text(
                I18n.s(R.string.s623) +
                    I18n.s(R.string.s624),
                14f,
                palette.subText,
            ),
        )
        card.addView(spacer(12))
        card.addView(
            bigButton(I18n.s(R.string.s625), primary = false) { openKofi() },
        )
        return card
    }

    private fun openKofi() {
        try {
            startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://ko-fi.com/harleynascimento"),
                ),
            )
        } catch (error: Exception) {
            recordStartupIssue(I18n.s(R.string.s626), error)
            Toast.makeText(
                this,
                I18n.s(R.string.s627),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun diagnosticCard(): View {
        val card = card()
        card.addView(kicker(I18n.s(R.string.s628)))
        card.addView(spacer(8))
        val selected = engineState.selected
        val lines = mutableListOf<String>()
        lines.add(I18n.s(R.string.s629) + BuildConfig.VERSION_NAME)
        lines.add(I18n.s(R.string.s630) + RustCore.version())
        for (issue in startupIssues) lines.add(issue)
        if (engineState.diagnosticError.isNotBlank()) {
            lines.add(engineState.diagnosticError)
        }
        RecordingStore.lastError?.let { lines.add(it) }
        RustCore.loadError?.let { lines.add(it) }
        if (startupIssues.isEmpty() &&
            engineState.diagnosticError.isBlank() &&
            RecordingStore.lastError == null &&
            RustCore.loadError == null
        ) {
            lines.add(I18n.s(R.string.s631))
        }
        lines.add(
            I18n.s(R.string.s632) +
                I18n.s(R.string.s633),
        )
        if (selected == null) {
            lines.add(I18n.s(R.string.s634))
        } else {
            lines.add(I18n.s(R.string.s635) + selected.name + ".")
            lines.add(I18n.s(R.string.s636) + selected.detail + ".")
        }
        if (engineState.sourceLabel.isNotBlank()) {
            lines.add(I18n.s(R.string.s637) + engineState.sourceLabel + ".")
        }
        if (engineState.effectsLabel.isNotBlank()) {
            lines.add(I18n.s(R.string.s638) + engineState.effectsLabel + ".")
        }
        if (engineState.routedVerified) {
            lines.add(
                I18n.s(R.string.s639) + engineState.routedName +
                    ", " + engineState.channels + I18n.s(R.string.s640) +
                    engineState.actualSampleRate + I18n.s(R.string.s641),
            )
        }
        lines.add(
            if (engineState.monitorEnabled) {
                I18n.s(R.string.s642) +
                    engineState.monitorVolumePercent + "%" +
                    if (engineState.monitorRoutedName.isNotBlank()) {
                        I18n.s(R.string.s643) + engineState.monitorRoutedName + "."
                    } else {
                        "."
                    }
            } else {
                I18n.s(R.string.s644)
            },
        )
        lines.add(
            I18n.s(R.string.s645) +
                I18n.s(R.string.s646),
        )
        card.addView(text(lines.joinToString("\n"), 13f, palette.subText))
        card.addView(spacer(12))
        card.addView(
            smallButton(I18n.s(R.string.riva_refresh_inputs)) {
                AudioEngine.refreshDevices()
                if (hasRecordPermission()) {
                    runBootStage(I18n.s(R.string.s143)) {
                        AudioEngine.startMonitor()
                    }
                }
                render()
            },
        )
        return card
    }


    private fun micDirectionLabel(direction: Int): String = when (direction) {
        MicDiagnostic.DIRECTION_FRONT -> I18n.s(R.string.micdiag_front)
        MicDiagnostic.DIRECTION_REAR -> I18n.s(R.string.micdiag_rear)
        else -> I18n.s(R.string.micdiag_auto)
    }

    private fun micSessionActive(): Boolean =
        engineState.recording || engineState.calibrating ||
            engineState.monitorEnabled || engineState.guidePlaying ||
            engineState.guideCountingDown

    private fun stopMicTest(renderAfter: Boolean) {
        val wasRunning = MicDiagnostic.isRunning || micTestDirection != null
        MicDiagnostic.stopTest()
        micTestDirection = null
        if (wasRunning) micTestStatus = I18n.s(R.string.micdiag_test_stopped)
        if (renderAfter && wasRunning) render()
    }

    private fun startMicTest(direction: Int) {
        if (micSessionActive()) {
            micTestStatus = I18n.s(R.string.micdiag_session_active)
            render()
            return
        }
        if (!hasRecordPermission()) {
            micPendingDirection = direction
            micTestStatus = I18n.s(R.string.micdiag_permission_needed)
            requestAudioPermissions()
            render()
            return
        }
        val error = MicDiagnostic.startTest(
            applicationContext,
            direction,
            object : MicDiagnostic.Listener {
                override fun onLevel(
                    testDirection: Int,
                    peakDb: Double,
                    rmsDb: Double,
                    active: String,
                ) {
                    runOnUiThread {
                        if (activityDestroyed ||
                            micTestDirection != testDirection
                        ) {
                            return@runOnUiThread
                        }
                        micTestActive = active
                        micLevelText?.text =
                            I18n.s(R.string.micdiag_level) + ": " +
                                formatDb(rmsDb) + " RMS, " +
                                I18n.s(R.string.micdiag_peak) + " " +
                                formatDb(peakDb)
                        micActiveText?.text = active
                    }
                }

                override fun onError(testDirection: Int, message: String) {
                    runOnUiThread {
                        if (micTestDirection == testDirection) {
                            micTestDirection = null
                            micTestStatus = message
                            render()
                        }
                    }
                }
            },
        )
        if (error != null) {
            micTestDirection = null
            micTestStatus = error
        } else {
            micTestDirection = direction
            micTestActive = ""
            micTestStatus = I18n.s(R.string.micdiag_testing) + ": " +
                micDirectionLabel(direction)
        }
        render()
    }

    private fun micDiagnosticCard(): View {
        if (micSnapshot.isBlank()) {
            micSnapshot = try {
                MicDiagnostic.snapshot(applicationContext)
            } catch (error: Throwable) {
                I18n.s(R.string.micdiag_read_error) + ": " +
                    (error.message ?: error.javaClass.simpleName)
            }
        }
        val card = card()
        card.addView(kicker(I18n.s(R.string.riva_diag)))
        card.addView(spacer(8))
        card.addView(text(I18n.s(R.string.riva_diag_sub), 13.5f, palette.muted))
        card.addView(spacer(10))
        card.addView(text(micSnapshot, 12f, palette.muted))
        card.addView(spacer(12))
        card.addView(text(I18n.s(R.string.micdiag_test_hint), 13f, palette.subText))
        if (micTestStatus.isNotBlank()) {
            card.addView(spacer(8))
            card.addView(
                text(micTestStatus, 13f, palette.text, bold = true),
            )
        }
        val level = text(
            I18n.s(R.string.micdiag_level) + ": " + formatDb(-120.0),
            14f,
            palette.text,
            bold = true,
        )
        micLevelText = level
        card.addView(spacer(8))
        card.addView(level)
        if (micTestActive.isNotBlank() || micTestDirection != null) {
            val active = text(micTestActive, 12f, palette.muted)
            micActiveText = active
            card.addView(spacer(8))
            card.addView(active)
        } else {
            micActiveText = null
        }
        card.addView(spacer(12))
        fun directionButton(label: String, direction: Int): View =
            smallButton(label, primary = micTestDirection == direction) {
                startMicTest(direction)
            }
        card.addView(
            buttonRow(
                listOf(
                    directionButton(
                        I18n.s(R.string.micdiag_auto),
                        MicDiagnostic.DIRECTION_AUTO,
                    ),
                    directionButton(
                        I18n.s(R.string.micdiag_front),
                        MicDiagnostic.DIRECTION_FRONT,
                    ),
                    directionButton(
                        I18n.s(R.string.micdiag_rear),
                        MicDiagnostic.DIRECTION_REAR,
                    ),
                ),
            ),
        )
        card.addView(spacer(8))
        card.addView(
            buttonRow(
                listOf(
                    smallButton(
                        I18n.s(R.string.micdiag_stop_test),
                        enabled = micTestDirection != null,
                    ) {
                        stopMicTest(renderAfter = true)
                    },
                    smallButton(I18n.s(R.string.micdiag_refresh)) {
                        micSnapshot = MicDiagnostic.snapshot(applicationContext)
                        render()
                    },
                ),
            ),
        )
        card.addView(spacer(8))
        card.addView(
            bigButton(I18n.s(R.string.micdiag_copy), primary = false) {
                val full = buildString {
                    append(micSnapshot)
                    if (micTestStatus.isNotBlank()) {
                        append("\n\n")
                        append(micTestStatus)
                    }
                    if (micTestActive.isNotBlank()) {
                        append("\n\n")
                        append(micTestActive)
                    }
                }
                val clipboard = getSystemService(CLIPBOARD_SERVICE)
                    as? ClipboardManager
                clipboard?.setPrimaryClip(
                    ClipData.newPlainText(
                        I18n.s(R.string.micdiag_title),
                        full,
                    ),
                )
                Toast.makeText(
                    this,
                    I18n.s(R.string.micdiag_copied),
                    Toast.LENGTH_SHORT,
                ).show()
            },
        )
        return card
    }

    private fun maybeCheckUpdate() {
        val checked = try {
            UpdateChecker.checkedToday(this)
        } catch (error: Throwable) {
            recordStartupIssue(I18n.s(R.string.s647), error)
            true
        }
        if (checked) return
        checkUpdate(manual = false)
    }

    private fun checkUpdate(manual: Boolean) {
        if (activityDestroyed || isFinishing) return
        if (updateChecking || updateDownloading) return
        updateChecking = true
        val generation = updateGeneration
        if (manual) {
            updateStatus = I18n.s(R.string.s648)
            render()
        }
        Thread {
            val result = try {
                UpdateChecker.latest()
            } catch (error: Throwable) {
                recordStartupIssue(I18n.s(R.string.s288), error)
                UpdateChecker.CheckResult.Failed(
                    I18n.s(R.string.s649) +
                        (error.message ?: error.javaClass.simpleName) + ".",
                )
            }
            runOnUiThread {
                if (activityDestroyed || isFinishing ||
                    generation != updateGeneration
                ) {
                    return@runOnUiThread
                }
                updateChecking = false
                when (result) {
                    is UpdateChecker.CheckResult.Found -> {
                        UpdateChecker.markChecked(this)
                        updateRelease = result.release
                        updateStatus = if (
                            UpdateChecker.isNewer(
                                BuildConfig.VERSION_NAME,
                                result.release.version,
                            )
                        ) {
                            I18n.s(R.string.s650) + result.release.version +
                                I18n.s(R.string.s651)
                        } else {
                            I18n.s(R.string.s652)
                        }
                    }
                    is UpdateChecker.CheckResult.Failed -> {
                        if (manual) updateStatus = result.reason
                    }
                }
                render()
            }
        }.start()
    }

    private fun downloadAndInstall(release: UpdateChecker.Release) {
        if (activityDestroyed || isFinishing) return
        if (updateDownloading) return
        val generation = updateGeneration
        if (release.apkUrl == null) {
            updateStatus =
                I18n.s(R.string.s653) +
                    "riva-" + release.version + I18n.s(R.string.s654) +
                    I18n.s(R.string.s659)
            render()
            return
        }
        updateDownloading = true
        updateProgress = null
        updateStatus = I18n.s(R.string.s655) + release.version + "."
        render()
        Thread {
            try {
                val file = UpdateChecker.downloadApk(this, release) { percent ->
                    runOnUiThread {
                        if (activityDestroyed || isFinishing ||
                            generation != updateGeneration
                        ) {
                            return@runOnUiThread
                        }
                        updateProgress = percent
                        updateStatus = if (percent == null) {
                            I18n.s(R.string.s655) + release.version + "."
                        } else {
                            I18n.s(R.string.s655) + release.version +
                                ": " + percent + I18n.s(R.string.s656)
                        }
                        updateDynamic()
                    }
                }
                runOnUiThread {
                    if (activityDestroyed || isFinishing ||
                        generation != updateGeneration
                    ) {
                        return@runOnUiThread
                    }
                    updateDownloading = false
                    updateProgress = 100
                    installDownloaded(file)
                }
            } catch (e: Throwable) {
                recordStartupIssue(I18n.s(R.string.s657), e)
                runOnUiThread {
                    if (activityDestroyed || isFinishing ||
                        generation != updateGeneration
                    ) {
                        return@runOnUiThread
                    }
                    updateDownloading = false
                    updateStatus = (e.message ?: I18n.s(R.string.s658)) +
                        I18n.s(R.string.s659)
                    render()
                }
            }
        }.start()
    }

    private fun installDownloaded(file: File) {
        if (activityDestroyed || isFinishing) return
        if (!ApkInstaller.canInstall(this)) {
            pendingInstallFile = file
            updateStatus =
                I18n.s(R.string.s660) +
                    I18n.s(R.string.s661)
            render()
            ApkInstaller.requestPermission(this)
            return
        }
        updateStatus = if (ApkInstaller.installApk(this, file)) {
            I18n.s(R.string.s662)
        } else {
            I18n.s(R.string.s663) +
                I18n.s(R.string.s292)
        }
        render()
    }
}
