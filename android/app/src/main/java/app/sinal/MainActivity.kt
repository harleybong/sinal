package app.sinal

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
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
 * Sinal, gravador seco por USB.
 *
 * A tela segue a prévia aprovada: cartão preto e vermelho com
 * entrada USB pelo nome, medidor de nível em dB, botão grande
 * de gravar e cartões de última gravação e atraso. Em janela
 * larga, a partir de 600dp, vira interface de tablet com trilho
 * lateral e duas colunas. No celular a navegação é barra
 * flutuante, com respiro no fim da rolagem.
 *
 * Temas claro, escuro e preto OLED nos Ajustes, padrão escuro
 * para bater com a prévia. Voltar navega dentro do app e só
 * fecha no fim da pilha. Sem barra preta no topo nos temas
 * claro e escuro, e no OLED as barras ficam pretas puras com
 * ícones e textos secundários em cinza claro legível.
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
        val lightBars: Boolean,
    )

    private var themeMode = ThemeMode.ESCURO
    private val red = Color.parseColor("#E63946")
    private val redDark = Color.parseColor("#C81E2B")
    private val redSoft = Color.parseColor("#FF8A94")

    private val palette: Palette
        get() = when (themeMode) {
            ThemeMode.CLARO -> Palette(
                bgTop = Color.parseColor("#FFF1F1"),
                bgMid = Color.parseColor("#FFF7F7"),
                bgBottom = Color.parseColor("#F7E8E9"),
                card = Color.argb(235, 255, 255, 255),
                cardStroke = Color.argb(38, 120, 30, 40),
                text = Color.parseColor("#211114"),
                subText = Color.parseColor("#4A3438"),
                muted = Color.parseColor("#75565C"),
                navInactive = Color.parseColor("#5E4348"),
                navBg = Color.argb(242, 255, 250, 250),
                inputBg = Color.argb(18, 160, 30, 45),
                lightBars = true,
            )
            ThemeMode.ESCURO -> Palette(
                bgTop = Color.parseColor("#2A1214"),
                bgMid = Color.parseColor("#171114"),
                bgBottom = Color.parseColor("#0D0A0C"),
                card = Color.argb(20, 255, 245, 245),
                cardStroke = Color.argb(36, 255, 245, 245),
                text = Color.parseColor("#FFF5F5"),
                subText = Color.parseColor("#D8C9CC"),
                muted = Color.parseColor("#B8A9AE"),
                navInactive = Color.parseColor("#CFC4C8"),
                navBg = Color.argb(235, 20, 12, 14),
                inputBg = Color.argb(15, 255, 245, 245),
                lightBars = false,
            )
            ThemeMode.OLED -> Palette(
                bgTop = Color.BLACK,
                bgMid = Color.BLACK,
                bgBottom = Color.BLACK,
                card = Color.BLACK,
                cardStroke = Color.argb(92, 255, 255, 255),
                text = Color.WHITE,
                subText = Color.parseColor("#E8DEE1"),
                muted = Color.parseColor("#CFC4C8"),
                navInactive = Color.parseColor("#D8C9CC"),
                navBg = Color.BLACK,
                inputBg = Color.BLACK,
                lightBars = false,
            )
        }

    private var tab = "Gravar"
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

    private var scrollView: ScrollView? = null
    private val scrollPositions = mutableMapOf<String, Int>()
    private var floatingNav: View? = null
    private var railPadding: ((Int, Int, Int) -> Unit)? = null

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RecordingTrace.install(this)
        runBootStage("ler preferências") {
            themeMode = when (prefs.getString("tema", "escuro")) {
                "claro" -> ThemeMode.CLARO
                "oled" -> ThemeMode.OLED
                else -> ThemeMode.ESCURO
            }
            compensationEnabled = prefs.getBoolean("compensacao_ligada", true)
            manualAdjustmentMs = prefs.getInt("ajuste_manual_ms", 0)
            if (savedInstanceState != null) {
                tab = savedInstanceState.getString("aba", "Gravar") ?: "Gravar"
                calibrationOpen =
                    savedInstanceState.getBoolean("calibracao_aberta", false)
                playerPath = savedInstanceState.getString("reproduzindo", "") ?: ""
            }
        }
        // Primeira tela antes de qualquer trabalho arriscado. Áudio,
        // arquivos e rede só entram depois do primeiro quadro, cada
        // etapa com erro próprio visível na tela.
        render()
        scheduleBoot()
    }

    private fun recordStartupIssue(stage: String, error: Throwable) {
        val detail = error.message?.takeIf { it.isNotBlank() }
            ?: error.javaClass.simpleName
        val line = "Etapa " + stage + ": " + error.javaClass.simpleName +
            ": " + detail
        if (!startupIssues.contains(line)) startupIssues.add(line)
        Log.e("Sinal", line, error)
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
            runBootStage("iniciar áudio e enumerar aparelhos") {
                AudioEngine.init(applicationContext)
            }
            runBootStage("recuperar gravações interrompidas") {
                recoveredCount = RecordingStore.recoverPartials(applicationContext)
            }
            runOnUiThread {
                if (activityDestroyed || isFinishing) return@runOnUiThread
                engineReady = true
                runBootStage("ligar tela ao motor de áudio") {
                    AudioEngine.addListener(this)
                }
                render()
                if (recoveredCount > 0) {
                    Toast.makeText(
                        this,
                        if (recoveredCount == 1) {
                            "Uma gravação interrompida foi recuperada na biblioteca."
                        } else {
                            "$recoveredCount gravações interrompidas foram " +
                                "recuperadas na biblioteca."
                        },
                        Toast.LENGTH_LONG,
                    ).show()
                }
                if (tab == "Gravar" && hasRecordPermission()) {
                    runBootStage("iniciar monitor da entrada") {
                        AudioEngine.startMonitor()
                    }
                }
                if (hasRecordPermission() &&
                    AudioEngine.state().monitorEnabled
                ) {
                    runBootStage("retomar retorno em segundo plano") {
                        RecordingService.startReturn(this)
                    }
                }
                findViewById<View>(android.R.id.content).postDelayed({
                    if (!activityDestroyed && !isFinishing) {
                        runBootStage("checar atualização") { maybeCheckUpdate() }
                    }
                }, 1500L)
            }
        }, "sinal-abertura").start()
    }

    override fun onResume() {
        super.onResume()
        if (!engineReady) return
        runBootStage("atualizar lista de aparelhos") {
            AudioEngine.refreshDevices()
        }
        runBootStage("retomar instalador da atualização") {
            val file = pendingInstallFile
            if (file != null && file.exists() && ApkInstaller.canInstall(this)) {
                pendingInstallFile = null
                if (!ApkInstaller.installApk(this, file)) {
                    updateStatus =
                        "APK baixado, mas o instalador não abriu. " +
                            "Toque em Procurar atualização para tentar de novo."
                    render()
                }
            }
        }
        if (tab == "Gravar" && hasRecordPermission()) {
            runBootStage("iniciar monitor da entrada") {
                AudioEngine.startMonitor()
            }
        }
        if (AudioEngine.state().monitorEnabled) {
            if (hasRecordPermission()) {
                runBootStage("retomar retorno em segundo plano") {
                    RecordingService.startReturn(this)
                }
            } else {
                runBootStage("desligar retorno sem permissão") {
                    RecordingService.stopReturn(this)
                }
            }
        }
        render()
    }

    override fun onPause() {
        super.onPause()
        scrollView?.let { scrollPositions[tab] = it.scrollY }
        // Prévia da guia pausa ao sair do app. Guia tocando
        // durante a gravação continua, com a tela apagada.
        if (engineReady) {
            runBootStage("pausar prévia da faixa guia") {
                AudioEngine.pauseGuidePreview()
            }
        }
        if (engineReady && !engineState.recording && !engineState.calibrating) {
            runBootStage("parar monitor da entrada") {
                AudioEngine.stopMonitor()
            }
        }
    }

    override fun onDestroy() {
        activityDestroyed = true
        runBootStage("desligar tela do motor de áudio") {
            AudioEngine.removeListener(this)
        }
        runBootStage("fechar reprodução") { stopPlayer(releaseOnly = true) }
        if (engineReady && !engineState.recording) {
            runBootStage("parar monitor da entrada") {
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
                    "tela redesenhou o estado gravando",
                )
            }
        } else {
            runBootStage("atualizar medidor") { updateDynamic() }
            if (state.recording && !traceDynamicMarked) {
                traceDynamicMarked = true
                RecordingTrace.mark(
                    this,
                    "medidor e tempo atualizaram gravando",
                )
            }
        }
    }

    private fun wide(): Boolean =
        resources.configuration.screenWidthDp >= 600

    @Deprecated("voltar tratado aqui")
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
                tab = tabHistory.removeAt(tabHistory.lastIndex)
                afterTabChange()
                render()
            }
            tab != "Gravar" -> {
                tab = "Gravar"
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
        tab = next
        afterTabChange()
        render()
    }

    private fun afterTabChange() {
        if (tab == "Gravar") {
            if (hasRecordPermission()) runBootStage("iniciar monitor da entrada") { AudioEngine.startMonitor() }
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
            if (hasRecordPermission() && tab == "Gravar") {
                runBootStage("iniciar monitor da entrada") { AudioEngine.startMonitor() }
            }
            if (AudioEngine.state().monitorEnabled) {
                if (hasRecordPermission()) {
                    runBootStage("ligar retorno em segundo plano") {
                        RecordingService.startReturn(this)
                    }
                } else {
                    runBootStage("desligar retorno sem permissão") {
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
            recordStartupIssue("abrir seletor da faixa guia", failure)
            Toast.makeText(
                this,
                "Nenhum seletor de arquivos de áudio foi " +
                    "encontrado neste aparelho.",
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
            safeAction("escolher faixa guia") {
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
        background = if (themeMode == ThemeMode.OLED) {
            rounded(Color.BLACK, 24, Color.argb(115, 230, 57, 70))
        } else {
            rounded(palette.card, 24, palette.cardStroke)
        }
        setPadding(dp(18), dp(18), dp(18), dp(18))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { setMargins(0, dp(8), 0, dp(8)) }
    }

    private fun kicker(value: String): TextView =
        text(value, 11f, if (themeMode == ThemeMode.CLARO) redDark else redSoft, true, 0.16f)

    private fun bigButton(
        label: String,
        primary: Boolean,
        enabled: Boolean = true,
        action: () -> Unit,
    ): TextView = text(
        label,
        16f,
        when {
            primary -> Color.WHITE
            themeMode == ThemeMode.CLARO -> redDark
            else -> palette.text
        },
        bold = true,
    ).apply {
        gravity = Gravity.CENTER
        background = if (primary) {
            rounded(red, 18)
        } else {
            rounded(
                palette.inputBg,
                18,
                if (themeMode == ThemeMode.OLED) {
                    Color.argb(92, 255, 255, 255)
                } else {
                    palette.cardStroke
                },
            )
        }
        setPadding(dp(16), dp(15), dp(16), dp(15))
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.45f
        contentDescription = label
        if (enabled) setOnClickListener { safeAction("toque em botão") { action() } }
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
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.45f
        contentDescription = label
        if (enabled) setOnClickListener { safeAction("toque em botão") { action() } }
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

    private fun formatSize(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(
            Locale("pt", "BR"),
            "%.0f KB",
            bytes / 1024.0,
        )
        else -> String.format(
            Locale("pt", "BR"),
            "%.1f MB",
            bytes / (1024.0 * 1024.0),
        )
    }

    private fun formatDb(db: Double): String =
        if (db <= -119.0) {
            "silêncio"
        } else {
            String.format(Locale("pt", "BR"), "%.1f dB", db)
        }

    private fun formatDate(millis: Long): String =
        SimpleDateFormat("dd/MM/yyyy 'às' HH:mm", Locale("pt", "BR"))
            .format(Date(millis))

    private fun totalCompensationMs(): Long {
        if (!compensationEnabled) return 0L
        val measured = engineState.calibrationMs?.roundToInt() ?: 0
        return (measured + manualAdjustmentMs).toLong()
    }

    private inner class StageBackground : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(canvas: Canvas) {
            try {
                drawInternal(canvas)
            } catch (error: Throwable) {
                Log.e("Sinal", "Falha ao desenhar fundo", error)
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
            paint.shader = RadialGradient(
                bounds.width() / 2f,
                0f,
                maxOf(1f, maxOf(bounds.width(), bounds.height()) * 1.1f),
                intArrayOf(palette.bgTop, palette.bgMid, palette.bgBottom),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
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
            recordStartupIssue("montar tela", error)
            renderFallback(error)
        }
    }

    private fun renderFallback(error: Throwable) {
        try {
            val lines = mutableListOf<String>()
            lines.add("Sinal")
            lines.add("")
            lines.add("A tela principal não montou neste aparelho.")
            lines.add("O erro ficou registrado abaixo para correção.")
            lines.add("")
            lines.addAll(startupIssues)
            if (startupIssues.isEmpty()) {
                lines.add(
                    "Etapa montar tela: " + error.javaClass.simpleName +
                        ": " + (error.message ?: "sem mensagem"),
                )
            }
            lines.add("")
            lines.add("Toque nesta tela para tentar montar de novo.")
            val message = TextView(this).apply {
                text = lines.joinToString("\n")
                textSize = 16f
                setTextColor(Color.parseColor("#FFF5F5"))
                setPadding(dp(24), dp(48), dp(24), dp(48))
                setOnClickListener { safeAction("tentar montar tela de novo") { render() } }
            }
            val scroll = ScrollView(this).apply {
                setBackgroundColor(Color.parseColor("#0D0A0C"))
                addView(message)
            }
            setContentView(scroll)
            prepareWindow()
            applySystemBars()
        } catch (fallbackError: Throwable) {
            Log.e("Sinal", "Tela de reserva também falhou", fallbackError)
            val message = TextView(this).apply {
                text = "Sinal: falha ao montar a tela. " +
                    error.javaClass.simpleName + ": " +
                    (error.message ?: "sem mensagem")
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
        card.addView(kicker("DIAGNÓSTICO DE ABERTURA"))
        card.addView(spacer(6))
        card.addView(
            text(
                "Algo falhou, mas a tela abriu. Guarde este texto " +
                    "se o problema continuar.",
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
                smallButton("Entendi, limpar este diagnóstico") {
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

        val frame = FrameLayout(this).apply { background = StageBackground() }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Respiro inicial antes de os insets chegarem. No
            // celular, 148dp embaixo cobrem a barra flutuante,
            // cerca de 84dp de altura mais 14dp de margem, com
            // folga para o fim da rolagem passar inteiro dela.
            if (wide()) {
                setPadding(dp(28), dp(20), dp(28), dp(28))
            } else {
                setPadding(dp(20), dp(14), dp(20), dp(148))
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
            row.addView(
                sideRail(),
                LinearLayout.LayoutParams(
                    dp(116),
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
                    dp(28),
                    top + dp(20),
                    right + dp(28),
                    bottom + dp(28),
                )
            } else {
                column.setPadding(
                    left + dp(20),
                    top + dp(14),
                    right + dp(20),
                    bottom + dp(148),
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
            "Biblioteca" -> libraryTab(column)
            "Ajustes" -> settingsTab(column)
            else -> recordTab(column)
        }
        setContentView(frame)
        prepareWindow()
        applySystemBars()
        val restore = scrollPositions[tab] ?: 0
        if (restore > 0) {
            scroll.post { scroll.scrollTo(0, restore) }
        }
        updateDynamic()
    }

    private fun statusLabel(): String = when {
        engineState.recording && engineState.recordingDual ->
            "Gravando duas faixas"
        engineState.recording -> "Gravando"
        engineState.calibrating -> "Calibrando"
        engineState.preparing || engineState.secondPreparing ->
            "Confirmando entrada"
        engineState.secondEnabled && engineState.routedVerified &&
            engineState.secondRoutedVerified -> "Duas faixas confirmadas"
        engineState.routedVerified ->
            engineState.routedName + " conectado"
        engineState.selected != null -> engineState.selected!!.name + " escolhido"
        engineState.devices.any { it.isUsb } -> "Escolha uma entrada USB"
        else -> "Sem entrada USB"
    }

    private fun topBar(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(10))
        }
        row.addView(
            text("Sinal", if (wide()) 32f else 25f, palette.text, bold = true),
        )
        row.addView(
            text(".", if (wide()) 32f else 25f, red, bold = true),
        )
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val pill = text(
            statusLabel(),
            11f,
            if (engineState.recording) Color.WHITE else palette.subText,
            bold = true,
        ).apply {
            background = rounded(
                when {
                    engineState.recording -> red
                    themeMode == ThemeMode.OLED -> Color.BLACK
                    else -> palette.inputBg
                },
                999,
                if (engineState.routedVerified || engineState.recording) {
                    Color.argb(153, 230, 57, 70)
                } else {
                    palette.cardStroke
                },
            )
            setPadding(dp(11), dp(7), dp(11), dp(7))
            maxLines = 1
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

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            setMeasuredDimension(dp(24), dp(24))
        }

        override fun onDraw(canvas: Canvas) {
            try {
                onDrawInternal(canvas)
            } catch (error: Throwable) {
                Log.e("Sinal", "Falha ao desenhar ícone", error)
            }
        }

        private fun onDrawInternal(canvas: Canvas) {
            if (width <= 0 || height <= 0) return
            val unit = width / 24f
            fun roundRect(x: Float, y: Float, x2: Float, y2: Float, radius: Float) {
                canvas.drawRoundRect(
                    RectF(x * unit, y * unit, x2 * unit, y2 * unit),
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
                "Gravar" -> {
                    roundRect(9f, 3f, 15f, 14f, 3f)
                    canvas.drawArc(
                        RectF(5.5f * unit, 8f * unit, 18.5f * unit, 18f * unit),
                        0f,
                        180f,
                        false,
                        stroke,
                    )
                    line(12f, 18f, 12f, 21f)
                    line(8.5f, 21f, 15.5f, 21f)
                }
                "Biblioteca" -> {
                    roundRect(5f, 3f, 19f, 21f, 2f)
                    line(9f, 3f, 9f, 21f)
                    line(12.5f, 8f, 16f, 8f)
                    line(12.5f, 12f, 16f, 12f)
                }
                else -> {
                    line(4f, 7f, 20f, 7f)
                    line(4f, 12f, 20f, 12f)
                    line(4f, 17f, 20f, 17f)
                    dot(15f, 7f, 2.2f)
                    dot(9f, 12f, 2.2f)
                    dot(16f, 17f, 2.2f)
                }
            }
        }
    }

    private fun bottomNav(): View {
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded(
                palette.navBg,
                32,
                if (themeMode == ThemeMode.OLED) {
                    Color.argb(128, 230, 57, 70)
                } else {
                    Color.argb(90, 230, 57, 70)
                },
            )
            elevation = if (themeMode == ThemeMode.OLED) 0f else dp(14).toFloat()
            clipToOutline = true
            setPadding(dp(8), dp(7), dp(8), dp(7))
        }
        for (name in listOf("Gravar", "Biblioteca", "Ajustes")) {
            val active = tab == name
            val foreground = if (active) Color.WHITE else palette.navInactive
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = if (active) rounded(red, 999) else null
                setPadding(dp(4), dp(6), dp(4), dp(6))
                contentDescription = name
                isSelected = active
                setOnClickListener { safeAction("trocar de aba") { goTab(name) } }
            }
            item.addView(
                NavIconView(name, foreground),
                LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                },
            )
            item.addView(
                text(name, 11f, foreground, bold = active).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(2), 0, 0)
                },
            )
            nav.addView(
                item,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply { setMargins(dp(2), 0, dp(2), 0) },
            )
        }
        nav.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM,
        ).apply { setMargins(dp(16), 0, dp(16), dp(14)) }
        return nav
    }

    private fun sideRail(): View {
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = rounded(
                if (themeMode == ThemeMode.OLED) Color.BLACK else palette.navBg,
                0,
                if (themeMode == ThemeMode.OLED) {
                    Color.argb(64, 255, 255, 255)
                } else {
                    null
                },
            )
            setPadding(dp(12), dp(24), dp(12), dp(24))
        }
        railPadding = { top, bottom, left ->
            rail.setPadding(left + dp(12), top + dp(24), dp(12), bottom + dp(24))
        }
        val logo = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        logo.addView(text("Sinal", 20f, palette.text, bold = true))
        logo.addView(text(".", 20f, red, bold = true))
        rail.addView(logo)
        rail.addView(spacer(28))
        for (name in listOf("Gravar", "Biblioteca", "Ajustes")) {
            val active = tab == name
            val foreground = if (active) Color.WHITE else palette.navInactive
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = rounded(
                    if (active) red else palette.inputBg,
                    18,
                    if (active) {
                        null
                    } else if (themeMode == ThemeMode.OLED) {
                        Color.argb(92, 255, 255, 255)
                    } else {
                        palette.cardStroke
                    },
                )
                setPadding(dp(6), dp(13), dp(6), dp(13))
                contentDescription = name
                isSelected = active
                setOnClickListener { safeAction("trocar de aba") { goTab(name) } }
            }
            item.addView(
                NavIconView(name, foreground),
                LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                },
            )
            item.addView(
                text(name, 13f, foreground, bold = active).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(4), 0, 0)
                },
            )
            rail.addView(
                item,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(0, dp(5), 0, dp(5)) },
            )
        }
        rail.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        rail.addView(
            text(
                "WAV seco\n44,1 kHz",
                11f,
                palette.muted,
                bold = true,
            ).apply { gravity = Gravity.CENTER },
        )
        return rail
    }

    private inner class MeterView : View(this) {
        var peakDb: Double = -120.0
        var rmsDb: Double = -120.0
        var holdDb: Double = -120.0
        var clipping: Boolean = false

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val holdPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dp(10).toFloat()
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1).toFloat()
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val width = MeasureSpec.getSize(widthSpec)
            setMeasuredDimension(width, dp(58))
        }

        private fun fraction(db: Double): Float =
            if (db.isNaN()) {
                0f
            } else {
                ((db + 60.0) / 60.0).toFloat().coerceIn(0f, 1f)
            }

        override fun onDraw(canvas: Canvas) {
            try {
                onDrawInternal(canvas)
            } catch (error: Throwable) {
                Log.e("Sinal", "Falha ao desenhar medidor", error)
            }
        }

        private fun onDrawInternal(canvas: Canvas) {
            if (width <= dp(4) || height <= 0) return
            val left = dp(2).toFloat()
            val right = width - dp(2).toFloat()
            val top = dp(8).toFloat()
            val barHeight = dp(22).toFloat()
            val radius = dp(11).toFloat()
            trackPaint.color = if (themeMode == ThemeMode.OLED) {
                Color.argb(46, 255, 255, 255)
            } else {
                palette.inputBg
            }
            canvas.drawRoundRect(
                RectF(left, top, right, top + barHeight),
                radius,
                radius,
                trackPaint,
            )
            val rmsRight = left + (right - left) * fraction(rmsDb)
            if (rmsRight > left + dp(4)) {
                fillPaint.color = Color.argb(120, 230, 57, 70)
                canvas.drawRoundRect(
                    RectF(left, top, rmsRight, top + barHeight),
                    radius,
                    radius,
                    fillPaint,
                )
            }
            val peakRight = left + (right - left) * fraction(peakDb)
            if (peakRight > left + dp(4)) {
                fillPaint.color = red
                canvas.drawRoundRect(
                    RectF(left, top + dp(6), peakRight, top + barHeight - dp(6)),
                    dp(5).toFloat(),
                    dp(5).toFloat(),
                    fillPaint,
                )
            }
            val holdX = left + (right - left) * fraction(holdDb)
            holdPaint.color = if (clipping) {
                Color.parseColor("#FFD166")
            } else {
                palette.text
            }
            canvas.drawRoundRect(
                RectF(holdX - dp(2), top - dp(3), holdX + dp(2), top + barHeight + dp(3)),
                dp(2).toFloat(),
                dp(2).toFloat(),
                holdPaint,
            )
            labelPaint.color = palette.muted
            tickPaint.color = palette.muted
            val marks = listOf(-60, -40, -20, -12, -6, 0)
            for (mark in marks) {
                val x = left + (right - left) * fraction(mark.toDouble())
                canvas.drawLine(
                    x,
                    top + barHeight + dp(5),
                    x,
                    top + barHeight + dp(10),
                    tickPaint,
                )
                val label = mark.toString()
                val labelWidth = labelPaint.measureText(label)
                val labelX = (x - labelWidth / 2f)
                    .coerceIn(left, right - labelWidth)
                canvas.drawText(
                    label,
                    labelX,
                    top + barHeight + dp(24),
                    labelPaint,
                )
            }
        }
    }

    private fun returnStatusLabel(): String {
        val state = engineState
        val lines = mutableListOf<String>()
        when {
            state.monitorError.isNotBlank() -> lines.add(state.monitorError)
            !state.monitorEnabled -> lines.add("Retorno desligado.")
            state.monitorActive && state.monitorRoutedName.isNotBlank() ->
                lines.add(
                    "Retorno tocando em " + state.monitorRoutedName +
                        ", saída real confirmada pelo Android.",
                )
            state.monitorActive && state.monitorPreferredName.isNotBlank() ->
                lines.add(
                    "Retorno ligado para " + state.monitorPreferredName +
                        ", confirmando a saída real com o Android.",
                )
            state.monitorActive ->
                lines.add("Retorno ligado, confirmando a saída com o Android.")
            state.monitorSource == 2 && state.secondSelected == null ->
                lines.add("Retorno ligado, esperando o aparelho da faixa 2.")
            state.monitorSource == 2 && !state.secondRoutedVerified ->
                lines.add(
                    "Retorno ligado, esperando a confirmação da faixa 2.",
                )
            state.selected == null && state.monitorSource != 2 ->
                lines.add("Retorno ligado, esperando uma entrada.")
            !state.routedVerified && state.monitorSource != 2 ->
                lines.add(
                    "Retorno ligado, esperando a confirmação da entrada.",
                )
            else -> lines.add("Retorno ligado.")
        }
        if (state.monitorEnabled || state.monitorActive) {
            lines.add(
                "Quadros escritos na saída: " +
                    state.monitorWrittenFrames +
                    ". Descartados só do retorno: " +
                    state.monitorDroppedFrames + ".",
            )
            val media = if (state.monitorMediaVolumePercent >= 0) {
                state.monitorMediaVolumePercent.toString() + "%"
            } else {
                "não lido"
            }
            lines.add(
                "Volume do retorno: " + state.monitorVolumePercent +
                    "%. Volume de mídia do aparelho: " + media +
                    ". Se estiver baixo demais, suba os dois com cuidado.",
            )
            if (state.monitorMediaVolumePercent == 0) {
                lines.add(
                    "O volume de mídia do aparelho está em zero, " +
                        "por isso o retorno não sai audível.",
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
                    "Contagem: a guia entra em $seconds s. " +
                        "A gravação já está rodando.",
                )
            }
            state.guidePlaying -> lines.add(
                "Guia tocando" +
                    if (state.guideOutputName.isNotBlank()) {
                        " em " + state.guideOutputName
                    } else {
                        ""
                    } +
                    if (state.recording) {
                        ", junto com a gravação."
                    } else {
                        " em prévia."
                    },
            )
            state.guidePaused -> lines.add(
                "Guia pausada." +
                    if (state.recording) {
                        " Continuar agora quebra o alinhamento " +
                            "de partida com a gravação."
                    } else {
                        ""
                    },
            )
            state.guideFinished -> lines.add(
                "Guia terminada." +
                    if (state.recording) {
                        " A gravação continua até você parar."
                    } else {
                        ""
                    },
            )
            state.guideName.isBlank() -> lines.add(
                "Nenhum arquivo de guia escolhido.",
            )
            !state.guideReady -> lines.add(
                "Guia parada. Escolha o arquivo de novo para usar.",
            )
            state.guideEnabled && state.guideCountdownEnabled ->
                lines.add(
                    "Guia armada e parada: ao gravar, a gravação " +
                        "começa na hora e a guia entra após a " +
                        "contagem de 3 segundos.",
                )
            state.guideEnabled -> lines.add(
                "Guia armada e parada: começa junto com a gravação.",
            )
            else -> lines.add(
                "Guia parada e desligada para a próxima " +
                    "gravação. Você pode ouvir antes pelo botão.",
            )
        }
        return lines.joinToString("\n")
    }

    private fun guidePositionLabel(): String {
        val state = engineState
        if (state.guideName.isBlank()) return ""
        return if (state.guideDurationMs > 0L) {
            "Posição " + formatDuration(state.guidePositionMs) +
                " de " + formatDuration(state.guideDurationMs)
        } else {
            "Posição " + formatDuration(state.guidePositionMs) +
                " · duração não lida"
        }
    }

    private fun updateDynamic() {
        statusPill?.text = statusLabel()
        meterView?.let { meter ->
            meter.peakDb = engineState.peakDb
            meter.rmsDb = engineState.rmsDb
            meter.holdDb = engineState.peakHoldDb
            meter.clipping = engineState.clippingSamples > 0
            meter.invalidate()
        }
        peakText?.text = formatDb(engineState.peakHoldDb)
        rmsText?.text = "RMS " + formatDb(engineState.rmsDb) +
            if (engineState.clippingSamples > 0) {
                " · clipping em " + engineState.clippingSamples + " amostras"
            } else {
                " · sem clipping"
            }
        meterView2?.let { meter ->
            meter.peakDb = engineState.secondPeakDb
            meter.rmsDb = engineState.secondRmsDb
            meter.holdDb = engineState.secondPeakHoldDb
            meter.clipping = engineState.secondClippingSamples > 0
            meter.invalidate()
        }
        peakText2?.text = formatDb(engineState.secondPeakHoldDb)
        rmsText2?.text = "RMS " + formatDb(engineState.secondRmsDb) +
            if (engineState.secondClippingSamples > 0) {
                " · clipping em " +
                    engineState.secondClippingSamples + " amostras"
            } else {
                " · sem clipping"
            }
        timerText?.text = formatDuration(engineState.elapsedMs)
        sizeText?.text = if (engineState.recording) {
            formatSize(engineState.bytesWritten) + " gravados" +
                if (engineState.recordingDual) {
                    " nos dois arquivos"
                } else {
                    ""
                }
        } else if (engineState.secondEnabled) {
            "Dois WAV separados · 44,1 kHz"
        } else {
            "WAV PCM 16 bits · 44,1 kHz"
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
        if (!wide()) {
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
                    1.15f,
                ).apply { setMargins(0, 0, dp(10), 0) },
            )
            addView(
                right,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    0.85f,
                ).apply { setMargins(dp(10), 0, 0, 0) },
            )
        }
    }

    private fun columnOf(vararg views: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            for (view in views) addView(view)
        }

    private fun recordTab(column: LinearLayout) {
        column.addView(
            text(
                "Gravação seca, sem processamento de voz",
                if (wide()) 30f else 23f,
                palette.text,
                bold = true,
            ).apply { setPadding(0, dp(6), 0, dp(4)) },
        )
        column.addView(
            text(
                "Escolha a entrada pelo nome e grave o sinal como ele chega. " +
                    "Com a faixa 2 ligada, outro aparelho grava ao " +
                    "mesmo tempo em arquivo separado da mesma sessão. " +
                    "Sem ganho automático, sem supressão de ruído e sem " +
                    "normalização escondida.",
                14f,
                palette.subText,
            ).apply { setPadding(0, 0, 0, dp(8)) },
        )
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
        val left = columnOf(
            inputCard(),
            secondInputCard(),
            meterCard(),
            returnCard(),
            guideCard(),
        )
        val right = columnOf(lastRecordingCard(), latencyCard(compact = true))
        column.addView(twoColumns(left, right))
    }

    private fun messageCard(message: String, isError: Boolean): View {
        val card = card()
        card.addView(kicker(if (isError) "ATENÇÃO" else "PRONTO"))
        card.addView(spacer(6))
        card.addView(text(message, 14f, palette.text))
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
            setMeasuredDimension(dp(24), dp(24))
        }

        override fun onDraw(canvas: Canvas) {
            try {
                onDrawInternal(canvas)
            } catch (error: Throwable) {
                Log.e("Sinal", "Falha ao desenhar seleção", error)
            }
        }

        private fun onDrawInternal(canvas: Canvas) {
            if (width <= 0 || height <= 0) return
            val center = width / 2f
            canvas.drawCircle(center, center, dp(9).toFloat(), stroke)
            if (selected) {
                canvas.drawCircle(center, center, dp(5).toFloat(), fill)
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
                if (selected) {
                    Color.argb(28, 230, 57, 70)
                } else {
                    palette.inputBg
                },
                18,
                if (selected) {
                    Color.argb(140, 230, 57, 70)
                } else if (themeMode == ThemeMode.OLED) {
                    Color.argb(92, 255, 255, 255)
                } else {
                    palette.cardStroke
                },
            )
            setPadding(dp(13), dp(12), dp(13), dp(12))
            contentDescription = "Usar " + device.name
            isSelected = selected
            alpha = if (blocked) 0.5f else 1f
            if (!engineState.recording && !blocked) {
                setOnClickListener {
                    safeAction("escolher aparelho") { action() }
                }
            }
        }
        row.addView(
            RadioView(selected),
            LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                setMargins(0, 0, dp(11), 0)
            },
        )
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        labels.addView(text(device.name, 16f, palette.text, bold = true))
        labels.addView(
            text(device.detail, 12f, palette.muted).apply {
                setPadding(0, dp(3), 0, 0)
            },
        )
        if (selected && confirmed) {
            labels.addView(
                text(
                    "Confirmado pelo Android como entrada ativa.",
                    12f,
                    if (themeMode == ThemeMode.CLARO) redDark else redSoft,
                    bold = true,
                ).apply { setPadding(0, dp(4), 0, 0) },
            )
        }
        if (blocked) {
            labels.addView(
                text(
                    blockedLabel,
                    12f,
                    palette.muted,
                    bold = true,
                ).apply { setPadding(0, dp(4), 0, 0) },
            )
        }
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
                ).apply { setMargins(0, dp(5), 0, dp(5)) },
            )
        }
    }

    private fun rateWarning(selected: AudioEngine.UsbInput?): View? {
        if (selected == null || selected.sampleRates.isEmpty() ||
            selected.sampleRates.contains(AudioEngine.SAMPLE_RATE)
        ) {
            return null
        }
        return text(
            "Esta entrada não declara 44,1 kHz. O arquivo sai em " +
                "44,1 kHz, mas o Android pode converter a taxa " +
                "antes de entregar o PCM.",
            13f,
            palette.subText,
        ).apply { setPadding(0, dp(6), 0, 0) }
    }

    private fun inputCard(): View {
        val card = card()
        card.addView(kicker("FAIXA 1 · ENTRADA"))
        card.addView(spacer(8))
        if (!hasRecordPermission()) {
            card.addView(
                text(
                    "O Android pede permissão de microfone para ler a " +
                        "entrada. O Sinal só abre as entradas na tela " +
                        "Gravar e enquanto grava.",
                    14f,
                    palette.subText,
                ),
            )
            card.addView(spacer(12))
            card.addView(
                bigButton("Permitir microfone", primary = true) {
                    requestAudioPermissions()
                },
            )
            card.addView(spacer(10))
        }
        if (engineState.devices.none { it.isUsb }) {
            card.addView(
                text(
                    "Nenhuma entrada USB de áudio conectada.",
                    17f,
                    palette.text,
                    bold = true,
                ),
            )
            card.addView(spacer(6))
            card.addView(
                text(
                    "Ligue o Tank-G v2 ou outro microfone USB, direto ou " +
                        "por hub. Ele aparece aqui e é selecionado " +
                        "sozinho, sem precisar tocar em nada. O " +
                        "microfone interno também pode ser a faixa 1, " +
                        "pelo toque na lista.",
                    14f,
                    palette.subText,
                ),
            )
            card.addView(spacer(6))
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
                        "Já está na faixa 2"
                    } else {
                        ""
                    },
                ) {
                    AudioEngine.select(device.key)
                    if (hasRecordPermission()) {
                        runBootStage("iniciar monitor da entrada") {
                            AudioEngine.startMonitor()
                        }
                    }
                },
            )
        }
        rateWarning(engineState.selected)?.let { card.addView(it) }
        if (engineState.selected == null &&
            engineState.devices.any { it.isUsb }
        ) {
            card.addView(spacer(6))
            card.addView(
                text(
                    "A entrada escolhida antes não está conectada. " +
                        "Escolha uma da lista para continuar.",
                    13f,
                    palette.subText,
                ),
            )
        }
        card.addView(spacer(10))
        card.addView(
            smallButton("Atualizar lista") {
                // Reserva manual. O caminho normal é automático:
                // abrir, ligar o cabo, reconectar e voltar ao
                // app detectam e selecionam sozinhos.
                AudioEngine.refreshDevices()
                if (hasRecordPermission()) {
                    runBootStage("iniciar monitor da entrada") {
                        AudioEngine.startMonitor()
                    }
                }
                render()
            },
        )
        return card
    }

    private fun secondInputCard(): View {
        val card = card()
        card.addView(kicker("FAIXA 2 · OPCIONAL"))
        card.addView(spacer(8))
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        switchRow.addView(
            text(
                "Gravar segunda faixa separada",
                16f,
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
            isChecked = engineState.secondEnabled
            isEnabled = !engineState.recording
            contentDescription = "Gravar segunda faixa separada"
            thumbTintList = ColorStateList.valueOf(
                if (engineState.secondEnabled) red else palette.muted,
            )
            trackTintList = ColorStateList.valueOf(
                if (engineState.secondEnabled) {
                    Color.argb(110, 230, 57, 70)
                } else {
                    Color.argb(70, 160, 160, 160)
                },
            )
            setOnCheckedChangeListener { _, checked ->
                safeAction("ligar ou desligar faixa 2") {
                    AudioEngine.setSecondEnabled(checked)
                    if (checked && hasRecordPermission()) {
                        runBootStage("iniciar monitor das faixas") {
                            AudioEngine.startMonitor()
                        }
                    }
                }
            }
        }
        switchRow.addView(toggle)
        card.addView(switchRow)
        card.addView(spacer(7))
        card.addView(
            text(
                "Outro aparelho ao mesmo tempo, dois USB no hub ou " +
                    "USB mais o microfone interno do celular. As " +
                    "duas faixas começam e param juntas e saem em " +
                    "dois WAV separados da mesma sessão, nunca " +
                    "misturadas em dois canais. O mesmo aparelho " +
                    "nas duas faixas não é aceito.",
                13f,
                palette.subText,
            ),
        )
        if (engineState.secondEnabled) {
            card.addView(spacer(8))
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
                            "Já está na faixa 1"
                        } else {
                            ""
                        },
                    ) {
                        AudioEngine.selectSecond(device.key)
                        if (hasRecordPermission()) {
                            runBootStage("iniciar monitor das faixas") {
                                AudioEngine.startMonitor()
                            }
                        }
                    },
                )
            }
            rateWarning(engineState.secondSelected)?.let {
                card.addView(it)
            }
            if (engineState.secondSelected == null) {
                card.addView(spacer(6))
                card.addView(
                    text(
                        "O aparelho da faixa 2 não está conectado. " +
                            "Ligue outro USB no hub, reconecte o " +
                            "escolhido ou toque em outro nome da lista.",
                        13f,
                        palette.subText,
                    ),
                )
            }
            if (engineState.secondError.isNotBlank()) {
                card.addView(spacer(8))
                card.addView(
                    text(
                        engineState.secondError,
                        13f,
                        if (themeMode == ThemeMode.CLARO) {
                            redDark
                        } else {
                            redSoft
                        },
                        bold = true,
                    ),
                )
            }
        }
        return card
    }

    private fun meterCard(): View {
        val card = card()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(kicker(if (engineState.secondEnabled) "NÍVEL · FAIXA 1" else "NÍVEL"))
        header.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val peak = text(
            formatDb(engineState.peakHoldDb),
            24f,
            palette.text,
            bold = true,
        )
        peakText = peak
        header.addView(peak)
        card.addView(header)
        card.addView(spacer(8))
        val meter = MeterView().apply {
            peakDb = engineState.peakDb
            rmsDb = engineState.rmsDb
            holdDb = engineState.peakHoldDb
            clipping = engineState.clippingSamples > 0
            contentDescription = "Medidor de nível em decibéis"
        }
        meterView = meter
        card.addView(
            meter,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(58),
            ),
        )
        val rms = text("", 13f, palette.subText, bold = true)
        rmsText = rms
        card.addView(rms)
        card.addView(spacer(8))
        val diagnostic = when {
            engineState.routedVerified -> {
                val channelsLabel = if (engineState.channels == 2) {
                    "estéreo"
                } else {
                    "mono"
                }
                engineState.sourceLabel + " · " + channelsLabel + " · " +
                    engineState.actualSampleRate + " Hz\n" +
                    engineState.effectsLabel + "."
            }
            engineState.preparing -> "Confirmando a entrada com o Android."
            engineState.selected != null && hasRecordPermission() ->
                "Confirmando a entrada automaticamente."
            else -> "Sem ganho automático. Sem supressão de ruído."
        }
        card.addView(text(diagnostic, 13f, palette.muted))
        if (engineState.secondEnabled) {
            card.addView(spacer(16))
            val header2 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header2.addView(kicker("NÍVEL · FAIXA 2"))
            header2.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            val peak2 = text(
                formatDb(engineState.secondPeakHoldDb),
                24f,
                palette.text,
                bold = true,
            )
            peakText2 = peak2
            header2.addView(peak2)
            card.addView(header2)
            card.addView(spacer(8))
            val meter2 = MeterView().apply {
                peakDb = engineState.secondPeakDb
                rmsDb = engineState.secondRmsDb
                holdDb = engineState.secondPeakHoldDb
                clipping = engineState.secondClippingSamples > 0
                contentDescription =
                    "Medidor de nível da faixa 2 em decibéis"
            }
            meterView2 = meter2
            card.addView(
                meter2,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(58),
                ),
            )
            val rms2 = text("", 13f, palette.subText, bold = true)
            rmsText2 = rms2
            card.addView(rms2)
            card.addView(spacer(8))
            val diagnostic2 = when {
                engineState.secondRoutedVerified -> {
                    val channelsLabel =
                        if (engineState.secondChannels == 2) {
                            "estéreo"
                        } else {
                            "mono"
                        }
                    engineState.secondRoutedName + " · " +
                        engineState.secondSourceLabel + " · " +
                        channelsLabel + " · " +
                        engineState.secondActualSampleRate + " Hz\n" +
                        engineState.secondEffectsLabel + "."
                }
                engineState.secondPreparing ->
                    "Confirmando o aparelho da faixa 2 com o Android."
                engineState.secondSelected != null &&
                    hasRecordPermission() ->
                    "Confirmando o aparelho da faixa 2 automaticamente."
                else -> "Escolha o aparelho da faixa 2 na lista."
            }
            card.addView(text(diagnostic2, 13f, palette.muted))
        }
        card.addView(spacer(14))
        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val timer = text(
            formatDuration(engineState.elapsedMs),
            30f,
            palette.text,
            bold = true,
        )
        timerText = timer
        timeRow.addView(timer)
        timeRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val size = text("", 13f, palette.muted, bold = true)
        sizeText = size
        timeRow.addView(size)
        card.addView(timeRow)
        card.addView(spacer(12))
        val canRecord = engineState.recording ||
            (hasRecordPermission() && engineState.routedVerified &&
                (!engineState.secondEnabled ||
                    engineState.secondRoutedVerified))
        val label = when {
            engineState.recording -> "Parar gravação"
            !hasRecordPermission() -> "Permitir microfone para gravar"
            engineState.selected == null -> "Conecte uma entrada USB"
            engineState.preparing -> "Confirmando faixa 1"
            !engineState.routedVerified ->
                "Aguardando confirmação da faixa 1"
            engineState.secondEnabled &&
                engineState.secondSelected == null ->
                "Conecte o aparelho da faixa 2"
            engineState.secondEnabled && engineState.secondPreparing ->
                "Confirmando faixa 2"
            engineState.secondEnabled &&
                !engineState.secondRoutedVerified ->
                "Aguardando confirmação da faixa 2"
            engineState.secondEnabled -> "Gravar duas faixas"
            else -> "Gravar"
        }
        card.addView(
            bigButton(
                label,
                primary = true,
                enabled = canRecord || !hasRecordPermission(),
            ) {
                when {
                    engineState.recording -> RecordingService.stop(this)
                    !hasRecordPermission() -> requestAudioPermissions()
                    else -> {
                        RecordingTrace.begin(this)
                        RecordingService.start(
                            this,
                            totalCompensationMs(),
                        )
                    }
                }
            },
        )
        if (!engineState.recording && engineState.serviceFailed &&
            engineState.routedVerified &&
            (!engineState.secondEnabled ||
                engineState.secondRoutedVerified)
        ) {
            card.addView(spacer(10))
            if (engineState.recordingIssue.isNotBlank()) {
                card.addView(
                    text(
                        engineState.recordingIssue,
                        13f,
                        if (themeMode == ThemeMode.CLARO) redDark else redSoft,
                        bold = true,
                    ),
                )
                card.addView(spacer(8))
            }
            card.addView(
                text(
                    "O serviço em primeiro plano não subiu, então nada " +
                        "foi gravado ainda. Você pode gravar direto " +
                        "mantendo o Sinal aberto e a tela acesa. " +
                        "Apagar a tela pode interromper essa gravação.",
                    13f,
                    palette.subText,
                ),
            )
            card.addView(spacer(10))
            card.addView(
                bigButton(
                    "Gravar mantendo o app aberto",
                    primary = false,
                ) {
                    RecordingTrace.begin(this)
                    RecordingTrace.mark(
                        this,
                        "clique em gravar direto, sem serviço",
                    )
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
        if (engineState.recording) {
            card.addView(spacer(8))
            card.addView(
                text(
                    if (engineState.directRecording) {
                        "Gravando direto, sem serviço em primeiro plano. " +
                            "Mantenha o Sinal aberto e a tela acesa."
                    } else {
                        "A gravação continua com a tela apagada. " +
                            "A notificação também tem botão de parar."
                    },
                    12f,
                    palette.muted,
                ),
            )
        }
        return card
    }


    private fun returnCard(): View {
        val card = card()
        card.addView(kicker("RETORNO"))
        card.addView(spacer(8))
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        switchRow.addView(
            text(
                "Ligar retorno",
                16f,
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
            isChecked = engineState.monitorEnabled
            contentDescription = "Ligar retorno de áudio"
            thumbTintList = ColorStateList.valueOf(
                if (engineState.monitorEnabled) red else palette.muted,
            )
            trackTintList = ColorStateList.valueOf(
                if (engineState.monitorEnabled) {
                    Color.argb(110, 230, 57, 70)
                } else {
                    Color.argb(70, 160, 160, 160)
                },
            )
            setOnCheckedChangeListener { _, checked ->
              safeAction("ligar ou desligar retorno") {
                if (checked) {
                    AudioEngine.setMonitorEnabled(true)
                    if (hasRecordPermission()) {
                        RecordingService.startReturn(this@MainActivity)
                        runBootStage("iniciar monitor da entrada") {
                            AudioEngine.startMonitor()
                        }
                    } else {
                        requestAudioPermissions()
                    }
                } else {
                    RecordingService.stopReturn(this@MainActivity)
                }
              }
            }
        }
        switchRow.addView(toggle)
        card.addView(switchRow)
        card.addView(spacer(7))
        card.addView(
            text(
                "Ouça a faixa escolhida enquanto monitora e enquanto grava. " +
                    "Ligado, o retorno continua tocando em segundo " +
                    "plano e com a tela apagada até você desligar, " +
                    "com notificação visível e consumo de bateria " +
                    "enquanto estiver ligado. O volume do retorno " +
                    "vale só para a cópia ouvida: o WAV e o medidor " +
                    "não mudam.",
                13f,
                palette.subText,
            ),
        )
        card.addView(spacer(8))
        card.addView(
            text(
                "Cuidado com microfonia se a saída for o alto-falante e " +
                    "a entrada for um microfone USB. O retorno pelo " +
                    "celular tem atraso perceptível, principalmente no " +
                    "Bluetooth. Com o Tank-G, o fone direto no pedal é " +
                    "o retorno imediato: se os dois estiverem audíveis, " +
                    "o som pode dobrar.",
                13f,
                palette.muted,
            ),
        )
        card.addView(spacer(12))
        val volumeLabel = text(
            "Volume do retorno: " + engineState.monitorVolumePercent + "%",
            14f,
            palette.text,
            bold = true,
        )
        card.addView(volumeLabel)
        val volumeSeek = SeekBar(this).apply {
            max = 100
            progress = engineState.monitorVolumePercent
            contentDescription = "Volume do retorno"
            progressTintList = ColorStateList.valueOf(red)
            thumbTintList = ColorStateList.valueOf(red)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    seekBar: SeekBar?,
                    progress: Int,
                    fromUser: Boolean,
                ) {
                    if (fromUser) {
                        AudioEngine.setMonitorVolume(progress)
                        volumeLabel.text = "Volume do retorno: " + progress + "%"
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        card.addView(volumeSeek)
        card.addView(spacer(8))
        card.addView(
            text(
                "O que ouvir no retorno",
                14f,
                palette.text,
                bold = true,
            ),
        )
        card.addView(spacer(6))
        card.addView(
            outputRow(
                name = "Faixa 1",
                detail = engineState.selected?.name
                    ?: "Aparelho da faixa 1",
                selected = engineState.monitorSource == 1,
            ) {
                AudioEngine.setMonitorSource(1)
            },
        )
        if (engineState.secondEnabled) {
            card.addView(
                outputRow(
                    name = "Faixa 2",
                    detail = engineState.secondSelected?.name
                        ?: "Aparelho da faixa 2",
                    selected = engineState.monitorSource == 2,
                ) {
                    AudioEngine.setMonitorSource(2)
                },
            )
            card.addView(
                outputRow(
                    name = "As duas faixas",
                    detail = "Misturadas só na cópia ouvida. " +
                        "Os dois WAV seguem separados e secos.",
                    selected = engineState.monitorSource == 3,
                ) {
                    AudioEngine.setMonitorSource(3)
                },
            )
        } else {
            card.addView(spacer(4))
            card.addView(
                text(
                    "Ligue a faixa 2 para poder ouvir a faixa 2 " +
                        "ou as duas juntas no retorno.",
                    12f,
                    palette.muted,
                ),
            )
        }
        card.addView(spacer(8))
        card.addView(
            text(
                "Saída do retorno",
                14f,
                palette.text,
                bold = true,
            ),
        )
        card.addView(spacer(6))
        card.addView(
            outputRow(
                name = "Automático",
                detail = "Fone quando houver, senão o alto-falante do celular. Nunca a saída USB do pedal.",
                selected = engineState.selectedOutputKey.isBlank(),
            ) {
                AudioEngine.selectOutput("")
            },
        )
        for (output in engineState.outputs) {
            card.addView(
                outputRow(
                    name = output.name,
                    detail = output.detail,
                    selected = output.key == engineState.selectedOutputKey,
                ) {
                    AudioEngine.selectOutput(output.key)
                },
            )
        }
        if (engineState.selectedOutputKey.isNotBlank() &&
            engineState.selectedOutput == null
        ) {
            card.addView(spacer(6))
            card.addView(
                text(
                    "A saída escolhida antes não está conectada. " +
                        "Escolha outra ou use Automático.",
                    13f,
                    palette.subText,
                ),
            )
        }
        card.addView(spacer(8))
        val status = text(
            returnStatusLabel(),
            13f,
            if (engineState.monitorError.isNotBlank()) {
                if (themeMode == ThemeMode.CLARO) redDark else redSoft
            } else {
                palette.subText
            },
            bold = true,
        )
        returnStatusText = status
        card.addView(status)
        return card
    }

    private fun switchRow(
        label: String,
        checked: Boolean,
        enabled: Boolean,
        description: String,
        action: (Boolean) -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(
            text(label, 16f, palette.text, bold = true),
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ),
        )
        val toggle = Switch(this).apply {
            isChecked = checked
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.45f
            contentDescription = description
            thumbTintList = ColorStateList.valueOf(
                if (checked) red else palette.muted,
            )
            trackTintList = ColorStateList.valueOf(
                if (checked) {
                    Color.argb(110, 230, 57, 70)
                } else {
                    Color.argb(70, 160, 160, 160)
                },
            )
            setOnCheckedChangeListener { _, value ->
                safeAction(description) { action(value) }
            }
        }
        row.addView(toggle)
        return row
    }

    /**
     * Cartão da faixa guia, no mesmo desenho dos outros.
     * A guia é só reprodução para tocar junto: nunca entra
     * no WAV, usa a mesma saída escolhida no cartão Retorno
     * e toca mesmo com o retorno desligado.
     */
    private fun guideCard(): View {
        val state = engineState
        val card = card()
        card.addView(kicker("FAIXA GUIA"))
        card.addView(spacer(8))
        card.addView(
            switchRow(
                label = "Usar faixa guia ao gravar",
                checked = state.guideEnabled,
                enabled = state.guideReady && !state.recording,
                description = "Usar faixa guia ao gravar",
            ) { checked ->
                AudioEngine.setGuideEnabled(checked)
            },
        )
        card.addView(spacer(7))
        card.addView(
            text(
                "Escolha um arquivo de áudio para tocar junto " +
                    "enquanto grava, como uma base ou um clique. " +
                    "A guia nunca entra no WAV: é só reprodução. " +
                    "Ela usa a mesma saída escolhida no cartão " +
                    "Retorno e toca mesmo com o retorno " +
                    "desligado. Parar a gravação para a guia " +
                    "junto, inclusive pela notificação. Se a " +
                    "guia terminar antes, a gravação continua.",
                13f,
                palette.subText,
            ),
        )
        card.addView(spacer(8))
        card.addView(
            text(
                "Com a contagem ligada, a gravação começa na " +
                    "hora do toque e a guia entra 3 segundos " +
                    "depois, para você se preparar. Os primeiros " +
                    "3 segundos do WAV ficam antes da guia. Sem " +
                    "contagem, a guia começa junto com a " +
                    "gravação. A sincronia é de partida, sem " +
                    "trava de relógio entre guia e captura.",
                13f,
                palette.muted,
            ),
        )
        card.addView(spacer(8))
        card.addView(
            text(
                "Cuidado com vazamento acústico: com a guia no " +
                    "alto-falante e o microfone interno do " +
                    "celular na faixa 2, a guia pode entrar " +
                    "pelo ar na faixa 2. Fone recomendado.",
                13f,
                palette.muted,
            ),
        )
        card.addView(spacer(12))
        if (state.guideName.isNotBlank()) {
            card.addView(
                text(state.guideName, 15f, palette.text, bold = true),
            )
            card.addView(spacer(4))
            val position = text(
                guidePositionLabel(),
                13f,
                palette.muted,
                bold = true,
            )
            guidePositionText = position
            card.addView(position)
            card.addView(spacer(10))
        }
        val chooseLabel = if (state.guideName.isBlank()) {
            "Escolher arquivo de áudio"
        } else {
            "Trocar arquivo"
        }
        if (state.guideName.isBlank()) {
            card.addView(
                bigButton(
                    chooseLabel,
                    primary = false,
                    enabled = !state.recording,
                ) {
                    openGuidePicker()
                },
            )
        } else {
            card.addView(
                buttonRow(
                    listOf(
                        smallButton(
                            chooseLabel,
                            enabled = !state.recording,
                        ) {
                            openGuidePicker()
                        },
                        smallButton(
                            "Remover",
                            enabled = !state.recording,
                        ) {
                            AudioEngine.clearGuide()
                        },
                    ),
                ),
            )
        }
        if (state.guideReady) {
            card.addView(spacer(10))
            val playLabel = when {
                state.guideCountingDown -> "Começar guia agora"
                state.guidePlaying -> "Pausar guia"
                state.guidePaused -> "Continuar guia"
                state.recording -> "Tocar guia de novo"
                else -> "Ouvir guia"
            }
            card.addView(
                bigButton(playLabel, primary = true) {
                    AudioEngine.toggleGuidePlayback()
                },
            )
            card.addView(spacer(12))
            val volumeLabel = text(
                "Volume da guia: " + state.guideVolumePercent + "%",
                14f,
                palette.text,
                bold = true,
            )
            card.addView(volumeLabel)
            val volumeSeek = SeekBar(this).apply {
                max = 100
                progress = state.guideVolumePercent
                contentDescription = "Volume da faixa guia"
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
                                AudioEngine.setGuideVolume(progress)
                                volumeLabel.text =
                                    "Volume da guia: " + progress + "%"
                            }
                        }

                        override fun onStartTrackingTouch(
                            seekBar: SeekBar?,
                        ) {
                        }

                        override fun onStopTrackingTouch(
                            seekBar: SeekBar?,
                        ) {
                        }
                    },
                )
            }
            card.addView(volumeSeek)
            card.addView(spacer(8))
            card.addView(
                switchRow(
                    label = "Repetir a guia",
                    checked = state.guideRepeat,
                    enabled = true,
                    description = "Repetir a faixa guia",
                ) { checked ->
                    AudioEngine.setGuideRepeat(checked)
                },
            )
            card.addView(spacer(8))
            card.addView(
                switchRow(
                    label = "Contagem de 3 segundos",
                    checked = state.guideCountdownEnabled,
                    enabled = !state.recording,
                    description = "Contagem de 3 segundos da faixa guia",
                ) { checked ->
                    AudioEngine.setGuideCountdown(checked)
                },
            )
        }
        card.addView(spacer(10))
        val status = text(
            guideStatusLabel(),
            13f,
            if (state.guideError.isNotBlank()) {
                if (themeMode == ThemeMode.CLARO) redDark else redSoft
            } else {
                palette.subText
            },
            bold = true,
        )
        guideStatusText = status
        card.addView(status)
        return card
    }

    private fun outputRow(
        name: String,
        detail: String,
        selected: Boolean,
        action: () -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(
                if (selected) {
                    Color.argb(28, 230, 57, 70)
                } else {
                    palette.inputBg
                },
                18,
                if (selected) {
                    Color.argb(140, 230, 57, 70)
                } else if (themeMode == ThemeMode.OLED) {
                    Color.argb(92, 255, 255, 255)
                } else {
                    palette.cardStroke
                },
            )
            setPadding(dp(13), dp(11), dp(13), dp(11))
            contentDescription = "Retorno em " + name
            isSelected = selected
            setOnClickListener { safeAction("escolher saída do retorno") { action() } }
        }
        row.addView(
            RadioView(selected),
            LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                setMargins(0, 0, dp(11), 0)
            },
        )
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        labels.addView(text(name, 15f, palette.text, bold = true))
        labels.addView(
            text(detail, 12f, palette.muted).apply {
                setPadding(0, dp(3), 0, 0)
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
                ).apply { setMargins(0, dp(4), 0, dp(4)) },
            )
        }
    }

    private fun recordingSummary(recording: RecordingStore.Recording): String {
        val channelsLabel = if (recording.channels == 2) "estéreo" else "mono"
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
            1 -> "Faixa 1 · "
            2 -> "Faixa 2 · "
            else -> ""
        }
        return trackLabel + formatDate(recording.modifiedAt) + " · " +
            duration + " · " +
            formatSize(recording.sizeBytes) + " · " + channelsLabel +
            " · " + recording.sampleRate + " Hz"
    }

    private fun recordingButtons(
        recording: RecordingStore.Recording,
    ): View = buttonRow(
        listOf(
            smallButton(
                if (playerPath == recording.file.absolutePath &&
                    playerPlaying
                ) {
                    "Pausar"
                } else {
                    "Ouvir"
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
            smallButton("Compartilhar") { shareRecording(recording) },
            smallButton("Apagar") { confirmDelete(recording) },
        ),
    )

    private fun lastRecordingCard(): View {
        val card = card()
        card.addView(kicker("ÚLTIMA GRAVAÇÃO"))
        card.addView(spacer(8))
        val recordings = RecordingStore.list(this)
        val last = recordings.firstOrNull()
        if (last == null) {
            card.addView(
                text(
                    "Nenhuma gravação ainda.",
                    16f,
                    palette.text,
                    bold = true,
                ),
            )
            card.addView(spacer(5))
            card.addView(
                text(
                    "A primeira faixa seca aparece aqui e na biblioteca.",
                    13f,
                    palette.subText,
                ),
            )
            return card
        }
        val session = if (last.trackNumber > 0) {
            recordings.filter {
                it.sessionKey == last.sessionKey && it.trackNumber > 0
            }.sortedBy { it.trackNumber }
        } else {
            listOf(last)
        }
        if (session.size > 1) {
            card.addView(
                text(
                    "Sessão com duas faixas separadas",
                    16f,
                    palette.text,
                    bold = true,
                ),
            )
            card.addView(spacer(5))
            card.addView(
                text(
                    last.sessionKey + " · dois WAV da mesma sessão",
                    13f,
                    palette.subText,
                ),
            )
            for (recording in session) {
                card.addView(spacer(12))
                card.addView(
                    text(recording.name, 15f, palette.text, bold = true),
                )
                card.addView(spacer(4))
                card.addView(
                    text(recordingSummary(recording), 13f, palette.subText),
                )
                card.addView(spacer(10))
                card.addView(recordingButtons(recording))
            }
            return card
        }
        card.addView(text(last.name, 16f, palette.text, bold = true))
        card.addView(spacer(5))
        card.addView(text(recordingSummary(last), 13f, palette.subText))
        card.addView(spacer(12))
        card.addView(recordingButtons(last))
        return card
    }

    private fun latencyCard(compact: Boolean): View {
        val card = card()
        card.addView(kicker("ATRASO"))
        card.addView(spacer(8))
        val measured = engineState.calibrationMs
        val measuredText = if (measured == null) {
            "Sem calibração para esta entrada."
        } else {
            String.format(
                Locale("pt", "BR"),
                "Estimativa do pipeline: %.0f ms.",
                measured,
            )
        }
        card.addView(text(measuredText, 16f, palette.text, bold = true))
        card.addView(spacer(5))
        card.addView(
            text(
                "Ajuste manual: " + manualAdjustmentMs + " ms. " +
                    "Total aplicado na próxima gravação: " +
                    totalCompensationMs() + " ms.",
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
                "Compensar na gravação",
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
            contentDescription = "Compensar atraso na gravação"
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
                            "Medindo"
                        } else {
                            "Calibrar"
                        },
                        primary = true,
                        enabled = !engineState.calibrating &&
                            !engineState.recording,
                    ) {
                        if (!hasRecordPermission()) {
                            requestAudioPermissions()
                        } else {
                            if (!engineState.monitoring) {
                                runBootStage("iniciar monitor da entrada") { AudioEngine.startMonitor() }
                                Toast.makeText(
                                    this,
                                    "Confirmando a entrada. Toque em Calibrar " +
                                        "de novo quando o medidor acordar.",
                                    Toast.LENGTH_LONG,
                                ).show()
                            } else {
                                AudioEngine.startCalibration()
                            }
                        }
                    },
                    smallButton(if (calibrationOpen) "Fechar ajuste" else "Ajustar") {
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
                    "A calibração mede a estimativa que o Android conhece " +
                        "do pipeline. Ela não inclui atraso escondido do " +
                        "aparelho USB. Use o ajuste manual para alinhar " +
                        "de ouvido: positivo apara o começo da faixa, " +
                        "negativo acrescenta silêncio no começo. Desligar " +
                        "a compensação grava o arquivo bruto, sem aparar " +
                        "nem preencher.",
                    13f,
                    palette.subText,
                ),
            )
            card.addView(spacer(12))
            val manualLabel = text(
                "Ajuste manual: " + manualAdjustmentMs + " ms",
                14f,
                palette.text,
                bold = true,
            )
            card.addView(manualLabel)
            val seek = SeekBar(this).apply {
                max = 1000
                progress = manualAdjustmentMs + 500
                contentDescription = "Ajuste manual de atraso em milissegundos"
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
                                "Ajuste manual: " + manualAdjustmentMs + " ms"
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
                        smallButton("Menos 10 ms") {
                            manualAdjustmentMs =
                                (manualAdjustmentMs - 10).coerceAtLeast(-500)
                            prefs.edit()
                                .putInt("ajuste_manual_ms", manualAdjustmentMs)
                                .apply()
                            render()
                        },
                        smallButton("Zerar") {
                            manualAdjustmentMs = 0
                            prefs.edit()
                                .putInt("ajuste_manual_ms", 0)
                                .apply()
                            render()
                        },
                        smallButton("Mais 10 ms") {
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

    private fun libraryTab(column: LinearLayout) {
        column.addView(
            text(
                "Biblioteca",
                if (wide()) 30f else 23f,
                palette.text,
                bold = true,
            ).apply { setPadding(0, dp(6), 0, dp(4)) },
        )
        column.addView(
            text(
                "WAV secos guardados neste aparelho. Ouça, compartilhe " +
                    "ou apague quando quiser.",
                14f,
                palette.subText,
            ).apply { setPadding(0, 0, 0, dp(8)) },
        )
        playerPanel()?.let { column.addView(it) }
        val recordings = RecordingStore.list(this)
        if (recordings.isEmpty()) {
            val card = card()
            card.addView(
                text(
                    "Nenhuma gravação ainda.",
                    17f,
                    palette.text,
                    bold = true,
                ),
            )
            card.addView(spacer(6))
            card.addView(
                text(
                    "Grave pela aba Gravar e a faixa aparece aqui, com " +
                        "duração, tamanho, canais e taxa.",
                    14f,
                    palette.subText,
                ),
            )
            card.addView(spacer(12))
            card.addView(
                bigButton("Ir para Gravar", primary = true) { goTab("Gravar") },
            )
            column.addView(card)
            return
        }
        // Sessão dupla entra agrupada: os dois WAV separados
        // da mesma sessão num cartão só, cada faixa com ouvir,
        // compartilhar e apagar próprios. Gravação simples
        // continua como sempre foi.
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
                    ).apply { setMargins(0, 0, dp(8), 0) },
                )
                if (index + 1 < groups.size) {
                    row.addView(
                        recordingGroupCard(groups[index + 1]),
                        LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f,
                        ).apply { setMargins(dp(8), 0, 0, 0) },
                    )
                } else {
                    row.addView(
                        View(this),
                        LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f,
                        ).apply { setMargins(dp(8), 0, 0, 0) },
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
        if (group.size == 1 && group.first().trackNumber == 0) {
            val recording = group.first()
            val card = card()
            card.addView(text(recording.name, 16f, palette.text, bold = true))
            card.addView(spacer(5))
            card.addView(
                text(recordingSummary(recording), 13f, palette.subText),
            )
            card.addView(spacer(12))
            card.addView(recordingButtons(recording))
            return card
        }
        val card = card()
        card.addView(kicker("SESSÃO · DUAS FAIXAS SEPARADAS"))
        card.addView(spacer(8))
        card.addView(
            text(
                group.first().sessionKey,
                16f,
                palette.text,
                bold = true,
            ),
        )
        card.addView(spacer(5))
        card.addView(
            text(
                if (group.size > 1) {
                    "Dois WAV separados da mesma sessão, começando " +
                        "e parando juntos."
                } else {
                    "Uma faixa desta sessão está na biblioteca. " +
                        "A outra pode ter sido apagada ou ficou vazia."
                },
                13f,
                palette.subText,
            ),
        )
        for (recording in group) {
            card.addView(spacer(14))
            card.addView(
                text(recording.name, 15f, palette.text, bold = true),
            )
            card.addView(spacer(4))
            card.addView(
                text(recordingSummary(recording), 13f, palette.subText),
            )
            card.addView(spacer(10))
            card.addView(recordingButtons(recording))
        }
        return card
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
                "Não consegui abrir esta gravação: " +
                    (e.message ?: "erro desconhecido") + ".",
                Toast.LENGTH_LONG,
            ).show()
        }
        if (tab != "Biblioteca") {
            tabHistory.add(tab)
            tab = "Biblioteca"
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
            playerTime?.text = formatDuration(position.toLong()) + " de " +
                formatDuration(duration.toLong())
            playerButton?.text = if (playerPlaying) "Pausar" else "Ouvir"
        } catch (_: Exception) {
        }
    }

    private fun playerPanel(): View? {
        if (playerPath.isBlank()) return null
        val file = File(playerPath)
        val recording = RecordingStore.parse(file) ?: return null
        val card = card()
        card.addView(kicker("OUVINDO"))
        card.addView(spacer(8))
        card.addView(text(recording.name, 17f, palette.text, bold = true))
        card.addView(spacer(5))
        card.addView(text(recordingSummary(recording), 13f, palette.subText))
        card.addView(spacer(10))
        val seek = SeekBar(this).apply {
            max = recording.durationMs.toInt().coerceAtLeast(1)
            progress = 0
            contentDescription = "Posição da gravação"
            progressTintList = ColorStateList.valueOf(red)
            thumbTintList = ColorStateList.valueOf(red)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    seekBar: SeekBar?,
                    progress: Int,
                    fromUser: Boolean,
                ) {
                    if (fromUser) {
                        try {
                            player?.seekTo(progress)
                        } catch (_: Exception) {
                        }
                        playerTime?.text = formatDuration(progress.toLong()) +
                            " de " + formatDuration(recording.durationMs)
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        playerSeek = seek
        card.addView(seek)
        val time = text(
            "00:00 de " + formatDuration(recording.durationMs),
            13f,
            palette.muted,
            bold = true,
        )
        playerTime = time
        card.addView(time)
        card.addView(spacer(12))
        val playButton = smallButton(
            if (playerPlaying) "Pausar" else "Ouvir",
            primary = true,
        ) {
            togglePlayer()
            render()
        }
        playerButton = playButton
        card.addView(
            buttonRow(
                listOf(
                    playButton,
                    smallButton("Compartilhar") { shareRecording(recording) },
                    smallButton("Fechar") {
                        stopPlayer(releaseOnly = false)
                        render()
                    },
                ),
            ),
        )
        if (playerPlaying) schedulePlayerUpdates()
        return card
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
            startActivity(Intent.createChooser(intent, "Compartilhar gravação"))
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Não consegui compartilhar: " +
                    (e.message ?: "erro desconhecido") + ".",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun confirmDelete(recording: RecordingStore.Recording) {
        AlertDialog.Builder(this)
            .setTitle("Apagar gravação")
            .setMessage(
                "Apagar " + recording.name + " deste aparelho? " +
                    "Não dá para desfazer.",
            )
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Apagar") { _, _ ->
                if (playerPath == recording.file.absolutePath) {
                    stopPlayer(releaseOnly = false)
                }
                if (recording.file.delete()) {
                    Toast.makeText(
                        this,
                        "Gravação apagada.",
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    Toast.makeText(
                        this,
                        "Não consegui apagar esta gravação.",
                        Toast.LENGTH_LONG,
                    ).show()
                }
                render()
            }
            .show()
    }

    private fun settingsTab(column: LinearLayout) {
        column.addView(
            text(
                "Ajustes",
                if (wide()) 30f else 23f,
                palette.text,
                bold = true,
            ).apply { setPadding(0, dp(6), 0, dp(4)) },
        )
        column.addView(
            text(
                "Aparência, atraso, atualização e apoio ao projeto.",
                14f,
                palette.subText,
            ).apply { setPadding(0, 0, 0, dp(8)) },
        )
        val left = columnOf(appearanceCard(), latencyCard(compact = false))
        val right = columnOf(updateCard(), kofiCard(), diagnosticCard())
        column.addView(twoColumns(left, right))
    }

    private fun appearanceCard(): View {
        val card = card()
        card.addView(kicker("APARÊNCIA"))
        card.addView(spacer(8))
        card.addView(
            text(
                "Tema do Sinal neste aparelho.",
                16f,
                palette.text,
                bold = true,
            ),
        )
        card.addView(spacer(6))
        card.addView(
            text(
                when (themeMode) {
                    ThemeMode.CLARO ->
                        "Claro: fundo claro com vermelho, barras do sistema " +
                            "transparentes e ícones escuros legíveis."
                    ThemeMode.ESCURO ->
                        "Escuro: preto e vermelho da prévia aprovada, com " +
                            "brilho radial e cartões levantados."
                    ThemeMode.OLED ->
                        "Preto OLED: fundo preto puro, cartões só no " +
                            "contorno e textos secundários em cinza claro " +
                            "para nada sumir."
                },
                13f,
                palette.subText,
            ),
        )
        card.addView(spacer(12))
        fun themeButton(label: String, mode: ThemeMode, stored: String): View =
            smallButton(label, primary = themeMode == mode) {
                if (themeMode != mode) {
                    themeMode = mode
                    prefs.edit().putString("tema", stored).apply()
                    render()
                }
            }
        card.addView(
            buttonRow(
                listOf(
                    themeButton("Claro", ThemeMode.CLARO, "claro"),
                    themeButton("Escuro", ThemeMode.ESCURO, "escuro"),
                    themeButton("Preto OLED", ThemeMode.OLED, "oled"),
                ),
            ),
        )
        return card
    }

    private fun updateBanner(): View? {
        val release = updateRelease ?: return null
        if (!UpdateChecker.isNewer(BuildConfig.VERSION_NAME, release.version)) {
            return null
        }
        if (tab == "Ajustes") return null
        val card = card()
        card.addView(kicker("ATUALIZAÇÃO"))
        card.addView(spacer(7))
        card.addView(
            text(
                "Sinal " + release.version + " disponível.",
                16f,
                palette.text,
                bold = true,
            ),
        )
        card.addView(spacer(10))
        card.addView(
            buttonRow(
                listOf(
                    smallButton("Baixar e instalar", primary = true) {
                        downloadAndInstall(release)
                    },
                    smallButton("Ver nos Ajustes") { goTab("Ajustes") },
                ),
            ),
        )
        return card
    }

    private fun updateCard(): View {
        val card = card()
        card.addView(kicker("ATUALIZAÇÃO"))
        card.addView(spacer(8))
        card.addView(
            text(
                "Sinal " + BuildConfig.VERSION_NAME,
                16f,
                palette.text,
                bold = true,
            ),
        )
        card.addView(spacer(5))
        card.addView(
            text(
                "A atualização vem das releases do GitHub do projeto. " +
                    "O download mostra progresso, confere tamanho e hash " +
                    "quando a release fornece, e abre o instalador do " +
                    "Android para você confirmar.",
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
                    "Versão nova: " + release.version + ".",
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
            updateChecking -> "Procurando"
            updateDownloading -> "Baixando"
            release != null &&
                UpdateChecker.isNewer(BuildConfig.VERSION_NAME, release.version) ->
                "Baixar e instalar " + release.version
            updateStatus.startsWith("Não consegui") ||
                updateStatus.startsWith("O GitHub") -> "Tentar de novo"
            else -> "Procurar atualização"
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
        card.addView(kicker("APOIE O PROJETO"))
        card.addView(spacer(8))
        card.addView(
            text(
                "Se o Sinal ajudar no seu som, você pode apoiar o " +
                    "projeto pelo Ko-fi.",
                14f,
                palette.subText,
            ),
        )
        card.addView(spacer(12))
        card.addView(
            bigButton("Abrir Ko-fi", primary = false) { openKofi() },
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
            recordStartupIssue("abrir Ko-fi", error)
            Toast.makeText(
                this,
                "Não consegui abrir o Ko-fi neste aparelho.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun diagnosticCard(): View {
        val card = card()
        card.addView(kicker("DIAGNÓSTICO"))
        card.addView(spacer(8))
        val selected = engineState.selected
        val lines = mutableListOf<String>()
        lines.add("Versão do app: " + BuildConfig.VERSION_NAME)
        lines.add("Núcleo Rust: " + RustCore.version())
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
            lines.add("Abertura: nenhuma falha registrada nesta sessão.")
        }
        lines.add(
            "Formato: WAV PCM 16 bits, 44,1 kHz, " +
                "estéreo ou mono conforme a entrada.",
        )
        if (selected == null) {
            lines.add("Entrada escolhida: nenhuma conectada.")
        } else {
            lines.add("Entrada escolhida: " + selected.name + ".")
            lines.add("Detalhe declarado: " + selected.detail + ".")
        }
        if (engineState.sourceLabel.isNotBlank()) {
            lines.add("Fonte: " + engineState.sourceLabel + ".")
        }
        if (engineState.effectsLabel.isNotBlank()) {
            lines.add("Efeitos da sessão: " + engineState.effectsLabel + ".")
        }
        if (engineState.routedVerified) {
            lines.add(
                "Entrada ativa confirmada: " + engineState.routedName +
                    ", " + engineState.channels + " canal ou canais, " +
                    engineState.actualSampleRate + " Hz.",
            )
        }
        lines.add(
            if (engineState.monitorEnabled) {
                "Retorno: ligado, volume " +
                    engineState.monitorVolumePercent + "%" +
                    if (engineState.monitorRoutedName.isNotBlank()) {
                        ", tocando em " + engineState.monitorRoutedName + "."
                    } else {
                        "."
                    }
            } else {
                "Retorno: desligado."
            },
        )
        lines.add(
            "Rede: só verificação de atualização e o Ko-fi ao tocar. " +
                "Sem conta, sem nuvem e sem rastreador.",
        )
        card.addView(text(lines.joinToString("\n"), 13f, palette.subText))
        return card
    }

    private fun maybeCheckUpdate() {
        val checked = try {
            UpdateChecker.checkedToday(this)
        } catch (error: Throwable) {
            recordStartupIssue("ler última checagem de atualização", error)
            true
        }
        if (checked) return
        checkUpdate(manual = false)
    }

    private fun checkUpdate(manual: Boolean) {
        if (updateChecking || updateDownloading) return
        updateChecking = true
        if (manual) {
            updateStatus = "Procurando atualização no GitHub."
            render()
        }
        Thread {
            val result = try {
                UpdateChecker.latest()
            } catch (error: Throwable) {
                recordStartupIssue("checar atualização", error)
                UpdateChecker.CheckResult.Failed(
                    "Não consegui checar atualização: " +
                        (error.message ?: error.javaClass.simpleName) + ".",
                )
            }
            runOnUiThread {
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
                            "Versão " + result.release.version +
                                " disponível para baixar."
                        } else {
                            "Você já está na versão mais nova."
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
        if (updateDownloading) return
        if (release.apkUrl == null) {
            updateStatus =
                "A versão nova não trouxe o APK exato " +
                    "sinal-" + release.version + ".apk. Nada foi baixado."
            render()
            return
        }
        updateDownloading = true
        updateProgress = null
        updateStatus = "Baixando Sinal " + release.version + "."
        render()
        Thread {
            try {
                val file = UpdateChecker.downloadApk(this, release) { percent ->
                    runOnUiThread {
                        updateProgress = percent
                        updateStatus = if (percent == null) {
                            "Baixando Sinal " + release.version + "."
                        } else {
                            "Baixando Sinal " + release.version +
                                ": " + percent + "%."
                        }
                        updateDynamic()
                    }
                }
                runOnUiThread {
                    updateDownloading = false
                    updateProgress = 100
                    installDownloaded(file)
                }
            } catch (e: Throwable) {
                recordStartupIssue("baixar atualização", e)
                runOnUiThread {
                    updateDownloading = false
                    updateStatus = (e.message ?: "Falha ao baixar.") +
                        " Toque em Tentar de novo quando quiser."
                    render()
                }
            }
        }.start()
    }

    private fun installDownloaded(file: File) {
        if (!ApkInstaller.canInstall(this)) {
            pendingInstallFile = file
            updateStatus =
                "Download pronto. Permita instalar apps desta fonte e " +
                    "volte: o instalador abre sozinho, sem baixar de novo."
            render()
            ApkInstaller.requestPermission(this)
            return
        }
        updateStatus = if (ApkInstaller.installApk(this, file)) {
            "Download conferido. Confirme a instalação no Android."
        } else {
            "APK baixado e conferido, mas o instalador não abriu. " +
                "Toque em Procurar atualização para tentar de novo."
        }
        render()
    }
}
