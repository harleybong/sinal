package app.sinal

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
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
                tab = when (savedInstanceState.getInt("aba_indice", 0)) {
                    1 -> I18n.s(R.string.s322)
                    2 -> I18n.s(R.string.s323)
                    else -> I18n.s(R.string.s279)
                }
                calibrationOpen =
                    savedInstanceState.getBoolean("calibracao_aberta", false)
                playerPath = savedInstanceState.getString("reproduzindo", "") ?: ""
            }
        }
        if (tab.isBlank()) tab = I18n.s(R.string.s279)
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
                if (tab == I18n.s(R.string.s279) && hasRecordPermission()) {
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
                    if (!activityDestroyed && !isFinishing) {
                        runBootStage(I18n.s(R.string.s288)) { maybeCheckUpdate() }
                    }
                }, 1500L)
            }
        }, "sinal-abertura").start()
    }

    override fun onResume() {
        super.onResume()
        if (!engineReady) return
        runBootStage(I18n.s(R.string.s289)) {
            AudioEngine.refreshDevices()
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
        if (tab == I18n.s(R.string.s279) && hasRecordPermission()) {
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
        render()
    }

    override fun onPause() {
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
        activityDestroyed = true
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
        outState.putInt(
            "aba_indice",
            when (tab) {
                I18n.s(R.string.s322) -> 1
                I18n.s(R.string.s323) -> 2
                else -> 0
            },
        )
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
                tab = tabHistory.removeAt(tabHistory.lastIndex)
                afterTabChange()
                render()
            }
            tab != I18n.s(R.string.s279) -> {
                tab = I18n.s(R.string.s279)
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
        if (tab == I18n.s(R.string.s279)) {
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
            if (hasRecordPermission() && tab == I18n.s(R.string.s279)) {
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

    private fun formatSize(bytes: Long): String = when {
        bytes < 1024L -> I18n.s(R.string.s307, bytes)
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
        override fun draw(canvas: Canvas) {
            try {
                drawInternal(canvas)
            } catch (error: Throwable) {
                Log.e("Sinal", I18n.s(R.string.s309), error)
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
            recordStartupIssue(I18n.s(R.string.s310), error)
            renderFallback(error)
        }
    }

    private fun renderFallback(error: Throwable) {
        try {
            val lines = mutableListOf<String>()
            lines.add("Sinal")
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
            Log.e("Sinal", I18n.s(R.string.s316), fallbackError)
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
            I18n.s(R.string.s322) -> libraryTab(column)
            I18n.s(R.string.s323) -> settingsTab(column)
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
            I18n.s(R.string.s324)
        engineState.recording -> I18n.s(R.string.s325)
        engineState.calibrating -> I18n.s(R.string.s326)
        engineState.preparing || engineState.secondPreparing ->
            I18n.s(R.string.s327)
        engineState.secondEnabled && engineState.routedVerified &&
            engineState.secondRoutedVerified -> I18n.s(R.string.s328)
        engineState.routedVerified ->
            engineState.routedName + I18n.s(R.string.s329)
        engineState.selected != null -> engineState.selected!!.name + I18n.s(R.string.s330)
        engineState.devices.any { it.isUsb } -> I18n.s(R.string.s331)
        else -> I18n.s(R.string.s332)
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
                Log.e("Sinal", I18n.s(R.string.s333), error)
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
                I18n.s(R.string.s279) -> {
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
                I18n.s(R.string.s322) -> {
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
        for (name in listOf(I18n.s(R.string.s279), I18n.s(R.string.s322), I18n.s(R.string.s323))) {
            val active = tab == name
            val foreground = if (active) Color.WHITE else palette.navInactive
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = if (active) rounded(red, 999) else null
                setPadding(dp(4), dp(6), dp(4), dp(6))
                contentDescription = name
                isSelected = active
                setOnClickListener { safeAction(I18n.s(R.string.s334)) { goTab(name) } }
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
        for (name in listOf(I18n.s(R.string.s279), I18n.s(R.string.s322), I18n.s(R.string.s323))) {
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
                setOnClickListener { safeAction(I18n.s(R.string.s334)) { goTab(name) } }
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
                I18n.s(R.string.s335),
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
                Log.e("Sinal", I18n.s(R.string.s336), error)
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
        return if (state.guideDurationMs > 0L) {
            I18n.s(R.string.s375) + formatDuration(state.guidePositionMs) +
                I18n.s(R.string.s376) + formatDuration(state.guideDurationMs)
        } else {
            I18n.s(R.string.s375) + formatDuration(state.guidePositionMs) +
                I18n.s(R.string.s377)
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
        rmsText?.text = I18n.s(R.string.s378) + formatDb(engineState.rmsDb) +
            if (engineState.clippingSamples > 0) {
                I18n.s(R.string.s379) + engineState.clippingSamples + I18n.s(R.string.s380)
            } else {
                I18n.s(R.string.s381)
            }
        meterView2?.let { meter ->
            meter.peakDb = engineState.secondPeakDb
            meter.rmsDb = engineState.secondRmsDb
            meter.holdDb = engineState.secondPeakHoldDb
            meter.clipping = engineState.secondClippingSamples > 0
            meter.invalidate()
        }
        peakText2?.text = formatDb(engineState.secondPeakHoldDb)
        rmsText2?.text = I18n.s(R.string.s378) + formatDb(engineState.secondRmsDb) +
            if (engineState.secondClippingSamples > 0) {
                I18n.s(R.string.s379) +
                    engineState.secondClippingSamples + I18n.s(R.string.s380)
            } else {
                I18n.s(R.string.s381)
            }
        timerText?.text = formatDuration(engineState.elapsedMs)
        sizeText?.text = if (engineState.recording) {
            formatSize(engineState.bytesWritten) + I18n.s(R.string.s382) +
                if (engineState.recordingDual) {
                    I18n.s(R.string.s383)
                } else {
                    ""
                }
        } else if (engineState.secondEnabled) {
            I18n.s(R.string.s384)
        } else {
            I18n.s(R.string.s385)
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
                I18n.s(R.string.s386),
                if (wide()) 30f else 23f,
                palette.text,
                bold = true,
            ).apply { setPadding(0, dp(6), 0, dp(4)) },
        )
        column.addView(
            text(
                I18n.s(R.string.s387) +
                    I18n.s(R.string.s388) +
                    I18n.s(R.string.s389) +
                    I18n.s(R.string.s390) +
                    I18n.s(R.string.s391),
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
        card.addView(kicker(if (isError) I18n.s(R.string.s392) else I18n.s(R.string.s393)))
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
                Log.e("Sinal", I18n.s(R.string.s394), error)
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
            contentDescription = I18n.s(R.string.s395) + device.name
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
                    I18n.s(R.string.s397),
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
            I18n.s(R.string.s398) +
                I18n.s(R.string.s399) +
                I18n.s(R.string.s400),
            13f,
            palette.subText,
        ).apply { setPadding(0, dp(6), 0, 0) }
    }

    private fun inputCard(): View {
        val card = card()
        card.addView(kicker(I18n.s(R.string.s401)))
        card.addView(spacer(8))
        if (!hasRecordPermission()) {
            card.addView(
                text(
                    I18n.s(R.string.s402) +
                        I18n.s(R.string.s403) +
                        I18n.s(R.string.s404),
                    14f,
                    palette.subText,
                ),
            )
            card.addView(spacer(12))
            card.addView(
                bigButton(I18n.s(R.string.s405), primary = true) {
                    requestAudioPermissions()
                },
            )
            card.addView(spacer(10))
        }
        if (engineState.devices.none { it.isUsb }) {
            card.addView(
                text(
                    I18n.s(R.string.s406),
                    17f,
                    palette.text,
                    bold = true,
                ),
            )
            card.addView(spacer(6))
            card.addView(
                text(
                    I18n.s(R.string.s407) +
                        I18n.s(R.string.s408) +
                        I18n.s(R.string.s409) +
                        I18n.s(R.string.s410) +
                        I18n.s(R.string.s411),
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
                        I18n.s(R.string.s412)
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
        rateWarning(engineState.selected)?.let { card.addView(it) }
        if (engineState.selected == null &&
            engineState.devices.any { it.isUsb }
        ) {
            card.addView(spacer(6))
            card.addView(
                text(
                    I18n.s(R.string.s413) +
                        I18n.s(R.string.s414),
                    13f,
                    palette.subText,
                ),
            )
        }
        card.addView(spacer(10))
        card.addView(
            smallButton(I18n.s(R.string.s415)) {
                // Reserva manual. O caminho normal é automático:
                // abrir, ligar o cabo, reconectar e voltar ao
                // app detectam e selecionam sozinhos.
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

    private fun secondInputCard(): View {
        val card = card()
        card.addView(kicker(I18n.s(R.string.s416)))
        card.addView(spacer(8))
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        switchRow.addView(
            text(
                I18n.s(R.string.s417),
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
            contentDescription = I18n.s(R.string.s417)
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
                safeAction(I18n.s(R.string.s064)) {
                    AudioEngine.setSecondEnabled(checked)
                    if (checked && hasRecordPermission()) {
                        runBootStage(I18n.s(R.string.s418)) {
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
                I18n.s(R.string.s419) +
                    I18n.s(R.string.s420) +
                    I18n.s(R.string.s421) +
                    I18n.s(R.string.s422) +
                    I18n.s(R.string.s423) +
                    I18n.s(R.string.s424),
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
                            I18n.s(R.string.s425)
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
            rateWarning(engineState.secondSelected)?.let {
                card.addView(it)
            }
            if (engineState.secondSelected == null) {
                card.addView(spacer(6))
                card.addView(
                    text(
                        I18n.s(R.string.s154) +
                            I18n.s(R.string.s426) +
                            I18n.s(R.string.s427),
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
        header.addView(kicker(if (engineState.secondEnabled) I18n.s(R.string.s428) else I18n.s(R.string.s429)))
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
            contentDescription = I18n.s(R.string.s430)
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
                    I18n.s(R.string.s431)
                } else {
                    I18n.s(R.string.s432)
                }
                engineState.sourceLabel + " · " + channelsLabel + " · " +
                    engineState.actualSampleRate + I18n.s(R.string.s433) +
                    engineState.effectsLabel + "."
            }
            engineState.preparing -> I18n.s(R.string.s434)
            engineState.selected != null && hasRecordPermission() ->
                I18n.s(R.string.s435)
            else -> I18n.s(R.string.s436)
        }
        card.addView(text(diagnostic, 13f, palette.muted))
        if (engineState.secondEnabled) {
            card.addView(spacer(16))
            val header2 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header2.addView(kicker(I18n.s(R.string.s437)))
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
                    I18n.s(R.string.s438)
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
                            I18n.s(R.string.s431)
                        } else {
                            I18n.s(R.string.s432)
                        }
                    engineState.secondRoutedName + " · " +
                        engineState.secondSourceLabel + " · " +
                        channelsLabel + " · " +
                        engineState.secondActualSampleRate + I18n.s(R.string.s433) +
                        engineState.secondEffectsLabel + "."
                }
                engineState.secondPreparing ->
                    I18n.s(R.string.s439)
                engineState.secondSelected != null &&
                    hasRecordPermission() ->
                    I18n.s(R.string.s440)
                else -> I18n.s(R.string.s441)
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
            engineState.recording -> I18n.s(R.string.s442)
            !hasRecordPermission() -> I18n.s(R.string.s443)
            engineState.selected == null -> I18n.s(R.string.s444)
            engineState.preparing -> I18n.s(R.string.s445)
            !engineState.routedVerified ->
                I18n.s(R.string.s446)
            engineState.secondEnabled &&
                engineState.secondSelected == null ->
                I18n.s(R.string.s447)
            engineState.secondEnabled && engineState.secondPreparing ->
                I18n.s(R.string.s448)
            engineState.secondEnabled &&
                !engineState.secondRoutedVerified ->
                I18n.s(R.string.s449)
            engineState.secondEnabled -> I18n.s(R.string.s450)
            else -> I18n.s(R.string.s279)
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
                    I18n.s(R.string.s451) +
                        I18n.s(R.string.s452) +
                        I18n.s(R.string.s453) +
                        I18n.s(R.string.s454),
                    13f,
                    palette.subText,
                ),
            )
            card.addView(spacer(10))
            card.addView(
                bigButton(
                    I18n.s(R.string.s455),
                    primary = false,
                ) {
                    RecordingTrace.begin(this)
                    RecordingTrace.mark(
                        this,
                        I18n.s(R.string.s456),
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
                        I18n.s(R.string.s457) +
                            I18n.s(R.string.s458)
                    } else {
                        I18n.s(R.string.s459) +
                            I18n.s(R.string.s460)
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
        card.addView(kicker(I18n.s(R.string.s461)))
        card.addView(spacer(8))
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        switchRow.addView(
            text(
                I18n.s(R.string.s462),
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
            contentDescription = I18n.s(R.string.s463)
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
              safeAction(I18n.s(R.string.s075)) {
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
              }
            }
        }
        switchRow.addView(toggle)
        card.addView(switchRow)
        card.addView(spacer(7))
        card.addView(
            text(
                I18n.s(R.string.s464) +
                    I18n.s(R.string.s465) +
                    I18n.s(R.string.s466) +
                    I18n.s(R.string.s467) +
                    I18n.s(R.string.s468) +
                    I18n.s(R.string.s469) +
                    I18n.s(R.string.s470),
                13f,
                palette.subText,
            ),
        )
        card.addView(spacer(8))
        card.addView(
            text(
                I18n.s(R.string.s471) +
                    I18n.s(R.string.s472) +
                    I18n.s(R.string.s473) +
                    I18n.s(R.string.s474) +
                    I18n.s(R.string.s475) +
                    I18n.s(R.string.s476),
                13f,
                palette.muted,
            ),
        )
        card.addView(spacer(12))
        val volumeLabel = text(
            I18n.s(R.string.s351) + engineState.monitorVolumePercent + "%",
            14f,
            palette.text,
            bold = true,
        )
        card.addView(volumeLabel)
        val volumeSeek = SeekBar(this).apply {
            max = 100
            progress = engineState.monitorVolumePercent
            contentDescription = I18n.s(R.string.s477)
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
                        volumeLabel.text = I18n.s(R.string.s351) + progress + "%"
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
                I18n.s(R.string.s478),
                14f,
                palette.text,
                bold = true,
            ),
        )
        card.addView(spacer(6))
        card.addView(
            outputRow(
                name = I18n.s(R.string.s479),
                detail = engineState.selected?.name
                    ?: I18n.s(R.string.s480),
                selected = engineState.monitorSource == 1,
            ) {
                AudioEngine.setMonitorSource(1)
            },
        )
        if (engineState.secondEnabled) {
            card.addView(
                outputRow(
                    name = I18n.s(R.string.s481),
                    detail = engineState.secondSelected?.name
                        ?: I18n.s(R.string.s482),
                    selected = engineState.monitorSource == 2,
                ) {
                    AudioEngine.setMonitorSource(2)
                },
            )
            card.addView(
                outputRow(
                    name = I18n.s(R.string.s483),
                    detail = I18n.s(R.string.s484) +
                        I18n.s(R.string.s485),
                    selected = engineState.monitorSource == 3,
                ) {
                    AudioEngine.setMonitorSource(3)
                },
            )
        } else {
            card.addView(spacer(4))
            card.addView(
                text(
                    I18n.s(R.string.s486) +
                        I18n.s(R.string.s487),
                    12f,
                    palette.muted,
                ),
            )
        }
        card.addView(spacer(8))
        card.addView(
            text(
                I18n.s(R.string.s488),
                14f,
                palette.text,
                bold = true,
            ),
        )
        card.addView(spacer(6))
        card.addView(
            outputRow(
                name = I18n.s(R.string.s489),
                detail = I18n.s(R.string.s490),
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
                    I18n.s(R.string.s491) +
                        I18n.s(R.string.s492),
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
        card.addView(kicker(I18n.s(R.string.s493)))
        card.addView(spacer(8))
        card.addView(
            switchRow(
                label = I18n.s(R.string.s494),
                checked = state.guideEnabled,
                enabled = state.guideReady && !state.recording,
                description = I18n.s(R.string.s494),
            ) { checked ->
                AudioEngine.setGuideEnabled(checked)
            },
        )
        card.addView(spacer(7))
        card.addView(
            text(
                I18n.s(R.string.s495) +
                    I18n.s(R.string.s496) +
                    I18n.s(R.string.s497) +
                    I18n.s(R.string.s498) +
                    I18n.s(R.string.s499) +
                    I18n.s(R.string.s500) +
                    I18n.s(R.string.s501) +
                    I18n.s(R.string.s502),
                13f,
                palette.subText,
            ),
        )
        card.addView(spacer(8))
        card.addView(
            text(
                I18n.s(R.string.s503) +
                    I18n.s(R.string.s504) +
                    I18n.s(R.string.s505) +
                    I18n.s(R.string.s506) +
                    I18n.s(R.string.s507) +
                    I18n.s(R.string.s508) +
                    I18n.s(R.string.s509),
                13f,
                palette.muted,
            ),
        )
        card.addView(spacer(8))
        card.addView(
            text(
                I18n.s(R.string.s510) +
                    I18n.s(R.string.s511) +
                    I18n.s(R.string.s512) +
                    I18n.s(R.string.s513),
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
            I18n.s(R.string.s514)
        } else {
            I18n.s(R.string.s515)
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
                            I18n.s(R.string.s516),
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
                state.guideCountingDown -> I18n.s(R.string.s517)
                state.guidePlaying -> I18n.s(R.string.s518)
                state.guidePaused -> I18n.s(R.string.s519)
                state.recording -> I18n.s(R.string.s520)
                else -> I18n.s(R.string.s521)
            }
            card.addView(
                bigButton(playLabel, primary = true) {
                    AudioEngine.toggleGuidePlayback()
                },
            )
            card.addView(spacer(12))
            val volumeLabel = text(
                I18n.s(R.string.s522) + state.guideVolumePercent + "%",
                14f,
                palette.text,
                bold = true,
            )
            card.addView(volumeLabel)
            val volumeSeek = SeekBar(this).apply {
                max = 100
                progress = state.guideVolumePercent
                contentDescription = I18n.s(R.string.s523)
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
                                    I18n.s(R.string.s522) + progress + "%"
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
                    label = I18n.s(R.string.s524),
                    checked = state.guideRepeat,
                    enabled = true,
                    description = I18n.s(R.string.s525),
                ) { checked ->
                    AudioEngine.setGuideRepeat(checked)
                },
            )
            card.addView(spacer(8))
            card.addView(
                switchRow(
                    label = I18n.s(R.string.s526),
                    checked = state.guideCountdownEnabled,
                    enabled = !state.recording,
                    description = I18n.s(R.string.s527),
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
            contentDescription = I18n.s(R.string.s528) + name
            isSelected = selected
            setOnClickListener { safeAction(I18n.s(R.string.s077)) { action() } }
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

    private fun lastRecordingCard(): View {
        val card = card()
        card.addView(kicker(I18n.s(R.string.s536)))
        card.addView(spacer(8))
        val recordings = RecordingStore.list(this)
        val last = recordings.firstOrNull()
        if (last == null) {
            card.addView(
                text(
                    I18n.s(R.string.s537),
                    16f,
                    palette.text,
                    bold = true,
                ),
            )
            card.addView(spacer(5))
            card.addView(
                text(
                    I18n.s(R.string.s538),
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
                    I18n.s(R.string.s539),
                    16f,
                    palette.text,
                    bold = true,
                ),
            )
            card.addView(spacer(5))
            card.addView(
                text(
                    last.sessionKey + I18n.s(R.string.s540),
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
        card.addView(kicker(I18n.s(R.string.s541)))
        card.addView(spacer(8))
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

    private fun libraryTab(column: LinearLayout) {
        column.addView(
            text(
                I18n.s(R.string.s322),
                if (wide()) 30f else 23f,
                palette.text,
                bold = true,
            ).apply { setPadding(0, dp(6), 0, dp(4)) },
        )
        column.addView(
            text(
                I18n.s(R.string.s568) +
                    I18n.s(R.string.s569),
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
                    I18n.s(R.string.s537),
                    17f,
                    palette.text,
                    bold = true,
                ),
            )
            card.addView(spacer(6))
            card.addView(
                text(
                    I18n.s(R.string.s570) +
                        I18n.s(R.string.s571),
                    14f,
                    palette.subText,
                ),
            )
            card.addView(spacer(12))
            card.addView(
                bigButton(I18n.s(R.string.s572), primary = true) { goTab(I18n.s(R.string.s279)) },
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
        card.addView(kicker(I18n.s(R.string.s573)))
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
                    I18n.s(R.string.s574) +
                        I18n.s(R.string.s575)
                } else {
                    I18n.s(R.string.s576) +
                        I18n.s(R.string.s577)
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
                I18n.s(R.string.s578) +
                    (e.message ?: I18n.s(R.string.s097)) + ".",
                Toast.LENGTH_LONG,
            ).show()
        }
        if (tab != I18n.s(R.string.s322)) {
            tabHistory.add(tab)
            tab = I18n.s(R.string.s322)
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
        } catch (_: Exception) {
        }
    }

    private fun playerPanel(): View? {
        if (playerPath.isBlank()) return null
        val file = File(playerPath)
        val recording = RecordingStore.parse(file) ?: return null
        val card = card()
        card.addView(kicker(I18n.s(R.string.s579)))
        card.addView(spacer(8))
        card.addView(text(recording.name, 17f, palette.text, bold = true))
        card.addView(spacer(5))
        card.addView(text(recordingSummary(recording), 13f, palette.subText))
        card.addView(spacer(10))
        val seek = SeekBar(this).apply {
            max = recording.durationMs.toInt().coerceAtLeast(1)
            progress = 0
            contentDescription = I18n.s(R.string.s580)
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
                            I18n.s(R.string.s376) + formatDuration(recording.durationMs)
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        playerSeek = seek
        card.addView(seek)
        val time = text(
            I18n.s(R.string.s581) + formatDuration(recording.durationMs),
            13f,
            palette.muted,
            bold = true,
        )
        playerTime = time
        card.addView(time)
        card.addView(spacer(12))
        val playButton = smallButton(
            if (playerPlaying) I18n.s(R.string.s532) else I18n.s(R.string.s533),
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
                    smallButton(I18n.s(R.string.s534)) { shareRecording(recording) },
                    smallButton(I18n.s(R.string.s582)) {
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
                if (recording.file.delete()) {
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
        column.addView(
            text(
                I18n.s(R.string.s323),
                if (wide()) 30f else 23f,
                palette.text,
                bold = true,
            ).apply { setPadding(0, dp(6), 0, dp(4)) },
        )
        column.addView(
            text(
                I18n.s(R.string.s592),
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
        card.addView(kicker(I18n.s(R.string.s593)))
        card.addView(spacer(8))
        card.addView(
            text(
                I18n.s(R.string.s594),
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
                        I18n.s(R.string.s595) +
                            I18n.s(R.string.s596)
                    ThemeMode.ESCURO ->
                        I18n.s(R.string.s597) +
                            I18n.s(R.string.s598)
                    ThemeMode.OLED ->
                        I18n.s(R.string.s599) +
                            I18n.s(R.string.s600) +
                            I18n.s(R.string.s601)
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
                    themeButton(I18n.s(R.string.s602), ThemeMode.CLARO, "claro"),
                    themeButton(I18n.s(R.string.s603), ThemeMode.ESCURO, "escuro"),
                    themeButton(I18n.s(R.string.s604), ThemeMode.OLED, "oled"),
                ),
            ),
        )
        card.addView(spacer(18))
        card.addView(kicker(I18n.s(R.string.language_title).uppercase(Locale.getDefault())))
        card.addView(spacer(8))
        card.addView(
            text(
                I18n.s(R.string.language_desc),
                13f,
                palette.subText,
            ),
        )
        card.addView(spacer(12))
        val languageChoice = I18n.stored(this)
        val sessionActive = engineState.recording ||
            engineState.monitorEnabled || engineState.guidePlaying
        fun languageButton(label: String, stored: String): View =
            smallButton(label, primary = languageChoice == stored) {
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
            }
        card.addView(
            buttonRow(
                listOf(
                    languageButton(
                        I18n.s(R.string.language_system),
                        I18n.SYSTEM,
                    ),
                    languageButton("Português", "pt"),
                ),
            ),
        )
        card.addView(spacer(8))
        card.addView(
            buttonRow(
                listOf(
                    languageButton("English", "en"),
                    languageButton("Español", "es"),
                ),
            ),
        )
        if (sessionActive) {
            card.addView(spacer(8))
            card.addView(
                text(
                    I18n.s(R.string.language_applies_reopen),
                    12f,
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
        if (tab == I18n.s(R.string.s323)) return null
        val card = card()
        card.addView(kicker(I18n.s(R.string.s605)))
        card.addView(spacer(7))
        card.addView(
            text(
                I18n.s(R.string.s606) + release.version + I18n.s(R.string.s607),
                16f,
                palette.text,
                bold = true,
            ),
        )
        card.addView(spacer(10))
        card.addView(
            buttonRow(
                listOf(
                    smallButton(I18n.s(R.string.s608), primary = true) {
                        downloadAndInstall(release)
                    },
                    smallButton(I18n.s(R.string.s609)) { goTab(I18n.s(R.string.s323)) },
                ),
            ),
        )
        return card
    }

    private fun updateCard(): View {
        val card = card()
        card.addView(kicker(I18n.s(R.string.s605)))
        card.addView(spacer(8))
        card.addView(
            text(
                I18n.s(R.string.s606) + BuildConfig.VERSION_NAME,
                16f,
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
        card.addView(kicker(I18n.s(R.string.s622)))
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
        if (updateChecking || updateDownloading) return
        updateChecking = true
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
        if (updateDownloading) return
        if (release.apkUrl == null) {
            updateStatus =
                I18n.s(R.string.s653) +
                    "sinal-" + release.version + I18n.s(R.string.s654)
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
                    updateDownloading = false
                    updateProgress = 100
                    installDownloaded(file)
                }
            } catch (e: Throwable) {
                recordStartupIssue(I18n.s(R.string.s657), e)
                runOnUiThread {
                    updateDownloading = false
                    updateStatus = (e.message ?: I18n.s(R.string.s658)) +
                        I18n.s(R.string.s659)
                    render()
                }
            }
        }.start()
    }

    private fun installDownloaded(file: File) {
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
