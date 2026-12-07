package com.edge.llm.server.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.edge.llm.server.api.AdminPinStore
import com.edge.llm.server.api.ApiKeyStore
import com.edge.llm.server.edge.OnnxEmbeddingEngine
import com.edge.llm.server.edge.OnnxNerEngine
import com.edge.llm.server.edge.OnnxRerankerEngine
import com.edge.llm.server.edge.WebUiManager
import com.edge.llm.server.model.FeasibilityLevel
import com.edge.llm.server.model.InferenceBackend
import com.edge.llm.server.model.ModelManager
import com.edge.llm.server.service.LlmServerService
import com.edge.llm.server.util.LogCategory
import com.edge.llm.server.util.ServerConsole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.PrintStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Date

/**
 * MainActivity: Slim, appliance-style Android control surface (CONTROL | LOGS).
 * Detailed testing, chat, model switching and edge helper tests live in the embedded Web UI (/ui).
 * Preserves the startup crash diagnostics screen and loading.marker OOM detection.
 */
class MainActivity : AppCompatActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var currentViewState = "MAIN" // "CRASH", "PERMISSION", "MAIN"

    private lateinit var rootLayout: LinearLayout
    private lateinit var statusIsland: StatusIsland
    private lateinit var controlScrollView: ScrollView
    private lateinit var logsScrollView: ScrollView
    private lateinit var controlTabBtn: Button
    private lateinit var logsTabBtn: Button

    // Server & Web UI card
    private lateinit var toggleServerBtn: Button
    private lateinit var webUiUrlLabel: TextView
    private lateinit var pinLabel: TextView
    private lateinit var wifiPill: Button
    private lateinit var allPill: Button
    private var selectedBindingInterface = "All"

    // LLM Engine card
    private lateinit var modelFileLabel: TextView
    private lateinit var modeRealPill: Button
    private lateinit var modeMockPill: Button
    private lateinit var backendCpuPill: Button
    private lateinit var backendGpuPill: Button
    private lateinit var backendNpuPill: Button
    private lateinit var ctxPills: Map<Int, Button>
    private lateinit var autoLoadOffPill: Button
    private lateinit var autoLoadOnPill: Button
    private lateinit var ramAuditLabel: TextView
    private lateinit var cacheStatusLabel: TextView
    private lateinit var loadModelBtn: Button
    private lateinit var unloadModelBtn: Button

    private var selectedModelPath: String? = null
    private var selectedModelName: String = "No file selected"
    private var isMockEngineSelected = false
    private var selectedBackend = InferenceBackend.GPU
    private var selectedMaxNumTokens = ModelManager.DEFAULT_MAX_NUM_TOKENS
    private var autoLoadOnStart = false

    // Edge Helpers summary card
    private lateinit var edgeSummaryLabel: TextView

    // Logs tab
    private lateinit var filterAllBtn: Button
    private lateinit var filterServerBtn: Button
    private lateinit var filterEngineBtn: Button
    private lateinit var filterUiBtn: Button
    private lateinit var fullSystemConsole: CollapsibleLogConsole
    private var activeLogFilter = "ALL"

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data ?: return@registerForActivityResult
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}

        Thread {
            val path = UriHelper.resolveUriToPath(this, uri)
            runOnUiThread {
                if (path != null) {
                    applySelectedModel(File(path))
                } else {
                    toast("Move .litertlm into /sdcard/Download/llm-server/models/ (zero-copy required)")
                }
            }
        }.start()
    }

    private val statusHandler = Handler(Looper.getMainLooper())
    private val statusRunnable = object : Runnable {
        override fun run() {
            if (currentViewState == "MAIN") {
                refreshDynamicUi()
                val dirty = LlmServerService.isServiceRunning || ModelManager.isModelLoaded || ModelManager.isLoading
                prefs().edit().putBoolean("clean_shutdown", !dirty).apply()
            }
            statusHandler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ServerConsole.logFile = File(filesDir, "persistent_logs.txt")

        // Global JVM crash handler (writes crash_log.txt shown on next launch)
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                FileOutputStream(File(filesDir, "crash_log.txt")).use { fos ->
                    PrintStream(fos).use { ps ->
                        ps.println("CRASH REPORT - ${Date()}")
                        ps.println("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
                        throwable.printStackTrace(ps)
                    }
                }
            } catch (_: Exception) {}
            defaultHandler?.uncaughtException(thread, throwable)
        }

        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111317"))
            setPadding(24, 24, 24, 24)
        }
        setContentView(rootLayout)

        // Clean legacy duplicate models & orphan artifacts (keeps 1-model GPU cache slot intact!)
        try {
            val cleaned = ModelManager.cleanupLegacyArtifacts(this)
            if (cleaned.filesDeleted > 0) {
                ServerConsole.log(LogCategory.UI, "Cleaned ${cleaned.filesDeleted} legacy artifacts (${cleaned.bytesFreed / (1024 * 1024)} MB freed).")
            }
        } catch (e: Exception) {
            ServerConsole.log(LogCategory.UI, "Legacy cleanup warning: ${e.message}")
        }

        // Crash diagnostics evaluation (including native OOM loading.marker)
        val crashFile = File(filesDir, "crash_log.txt")
        ModelManager.consumeStaleLoadingMarker(filesDir)?.let { diagnosis ->
            try {
                crashFile.writeText(
                    "⚠️ MODEL LOAD INTERRUPTED - ${Date()}\n" +
                        "Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})\n\n$diagnosis\n"
                )
            } catch (_: Exception) {}
        }

        val prefs = prefs()
        val cleanShutdown = prefs.getBoolean("clean_shutdown", true)
        if (!cleanShutdown && !crashFile.exists()) {
            try {
                FileOutputStream(crashFile).use { fos ->
                    PrintStream(fos).use { ps ->
                        ps.println("⚠️ SYSTEM DIAGNOSTICS - POTENTIAL NATIVE CRASH OR LMK")
                        ps.println("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
                        ps.println("Timestamp: ${Date()}")
                        ps.println("\nThe app terminated unexpectedly without a clean shutdown (likely OOM/LMK or native crash).")
                        ps.println("Recommendations: try CPU backend, CTX 1K/2K, or a smaller 2B model.")
                    }
                }
            } catch (_: Exception) {}
        }

        if (crashFile.exists()) {
            val twoHoursMs = 2 * 60 * 60 * 1000L
            if (System.currentTimeMillis() - crashFile.lastModified() < twoHoursMs) {
                setupCrashDiagnosticsView(crashFile.readText())
                return
            } else {
                crashFile.delete()
            }
        }

        prefs.edit().putBoolean("clean_shutdown", false).apply()
        checkPermissionsAndProceed()
    }

    override fun onResume() {
        super.onResume()
        statusHandler.post(statusRunnable)
        when (currentViewState) {
            "PERMISSION" -> checkPermissionsAndProceed()
            "MAIN" -> refreshDynamicUi()
        }
    }

    override fun onPause() {
        super.onPause()
        statusHandler.removeCallbacks(statusRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()
        statusHandler.removeCallbacks(statusRunnable)
        // Note: 1-model GPU cache slot is intentionally preserved across restarts.
    }

    private fun prefs() = getSharedPreferences("llm_server_prefs", Context.MODE_PRIVATE)

    private fun checkPermissionsAndProceed() {
        if (hasNotificationPermission() && hasStoragePermission()) {
            setupMainView()
        } else {
            setupPermissionOnboardingView()
        }
    }

    // --- VIEW 1: CRASH DIAGNOSTICS ---

    private fun setupCrashDiagnosticsView(crashText: String) {
        currentViewState = "CRASH"
        rootLayout.removeAllViews()

        rootLayout.addView(TextView(this).apply {
            text = "⚠️ System Crash Diagnostics"
            textSize = 19f
            setTextColor(Color.parseColor("#FF5252"))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 8)
        })

        rootLayout.addView(TextView(this).apply {
            text = "Auto-load was skipped to prevent boot loops."
            textSize = 12f
            setTextColor(Color.parseColor("#8B94A5"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 16)
        })

        val scroller = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                setMargins(0, 0, 0, 14)
            }
            addView(TextView(context).apply {
                text = crashText
                textSize = 10.5f
                setTextColor(Color.parseColor("#00E676"))
                setBackgroundColor(Color.parseColor("#0A0C10"))
                setPadding(20, 20, 20, 20)
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
            })
        }
        rootLayout.addView(scroller)

        val mem = ModelManager.getSystemMemoryInfo(this)
        rootLayout.addView(TextView(this).apply {
            text = "Current RAM: ${mem.formatPhysicalRam()}"
            textSize = 11f
            setTextColor(Color.parseColor("#CCCCCC"))
            typeface = Typeface.MONOSPACE
            setPadding(0, 0, 0, 14)
        })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Button(this).apply {
            text = "Copy Report"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#374151"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(0, 0, 12, 0) }
            setOnClickListener {
                copyToClipboard("Crash report", crashText)
                text = "Copied!"
            }
        })
        row.addView(Button(this).apply {
            text = "Dismiss & Open"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2563EB"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                File(filesDir, "crash_log.txt").delete()
                prefs().edit().putBoolean("clean_shutdown", true).apply()
                checkPermissionsAndProceed()
            }
        })
        rootLayout.addView(row)
    }

    // --- VIEW 2: PERMISSION ONBOARDING ---

    private fun setupPermissionOnboardingView() {
        currentViewState = "PERMISSION"
        rootLayout.removeAllViews()

        rootLayout.addView(TextView(this).apply {
            text = "Edge LLM Server Setup"
            textSize = 20f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 20, 0, 10)
        })
        rootLayout.addView(TextView(this).apply {
            text = "Grant Notifications (for 24/7 Foreground Service) and All Files Access (for zero-copy .litertlm & ONNX models)."
            textSize = 12.5f
            setTextColor(Color.parseColor("#8B94A5"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 20)
        })

        val hasNotif = hasNotificationPermission()
        rootLayout.addView(makeCard().apply {
            addView(sectionTitle(if (hasNotif) "🟢 Notifications: GRANTED" else "🔴 Notifications: REQUIRED"))
            addView(Button(this@MainActivity).apply {
                text = if (hasNotif) "Granted" else "Enable Notifications"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#2563EB"))
                setVisualEnabled(!hasNotif)
                setOnClickListener { requestNotificationPermission() }
            })
        })

        val hasStore = hasStoragePermission()
        rootLayout.addView(makeCard().apply {
            addView(sectionTitle(if (hasStore) "🟢 Storage Access: GRANTED" else "🔴 Storage Access: REQUIRED"))
            addView(Button(this@MainActivity).apply {
                text = if (hasStore) "Granted" else "Grant Storage Access"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#D97706"))
                setVisualEnabled(!hasStore)
                setOnClickListener { requestStoragePermission() }
            })
        })
    }

    // --- VIEW 3: SLIM 2-TAB MAIN VIEW ---

    private fun setupMainView() {
        currentViewState = "MAIN"
        rootLayout.removeAllViews()

        statusIsland = StatusIsland(this)
        rootLayout.addView(statusIsland)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        rootLayout.addView(content)

        buildControlTab()
        buildLogsTab()
        content.addView(controlScrollView)
        content.addView(logsScrollView)

        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#171A21"))
            setPadding(8, 10, 8, 10)
        }
        controlTabBtn = Button(this).apply {
            text = "[ CONTROL ]"
            textSize = 11f
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(0, 0, 6, 0) }
            setOnClickListener { switchTab(0) }
        }
        logsTabBtn = Button(this).apply {
            text = "[ LOGS ]"
            textSize = 11f
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { switchTab(1) }
        }
        tabBar.addView(controlTabBtn)
        tabBar.addView(logsTabBtn)
        rootLayout.addView(tabBar)

        ServerConsole.logListener = { entry ->
            runOnUiThread {
                if (entry.message == "CLEAR_LOGS") fullSystemConsole.clear() else refreshLogsView()
            }
        }

        loadPersistedSettings()
        switchTab(0)
        refreshDynamicUi()
        refreshLogsView()
    }

    private fun buildControlTab() {
        controlScrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 4, 0, 16)
        }
        controlScrollView.addView(box)

        // Card 1: Server & Web UI
        val serverCard = makeCard()
        serverCard.addView(sectionTitle("[ DAEMON & WEB UI ]"))

        toggleServerBtn = Button(this).apply {
            text = "START SERVER"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#15803D"))
            setOnClickListener { toggleServer() }
        }
        serverCard.addView(toggleServerBtn)

        val bindRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 12, 0, 8)
        }
        wifiPill = pillButton("Wi-Fi Only") { setInterfaceBinding("Wi-Fi") }
        allPill = pillButton("All (0.0.0.0)") { setInterfaceBinding("All") }
        bindRow.addView(wifiPill, weightedParams(8))
        bindRow.addView(allPill, weightedParams(0))
        serverCard.addView(bindRow)

        webUiUrlLabel = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#93C5FD"))
            setPadding(0, 6, 0, 8)
        }
        serverCard.addView(webUiUrlLabel)

        val webActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        webActions.addView(smallBtn("Copy /ui URL", "#263042") {
            val url = currentWebUiUrl()
            copyToClipboard("Web UI URL", url)
            toast("Copied: $url")
        }, weightedParams(8))
        webActions.addView(smallBtn("Open in Browser", "#2563EB") {
            if (!LlmServerService.isServiceRunning) {
                toast("Start server first")
            } else {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(currentWebUiUrl())))
            }
        }, weightedParams(0))
        serverCard.addView(webActions)

        val securityRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 12, 0, 0)
        }
        pinLabel = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#CBD5E1"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        securityRow.addView(pinLabel)
        securityRow.addView(smallBtn("PIN", "#263042") { showPinDialog() }.apply { setPadding(18, 8, 18, 8) })
        securityRow.addView(smallBtn("API Key", "#263042") { showApiKeyDialog() }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(8, 0, 0, 0)
            }
            setPadding(18, 8, 18, 8)
        })
        securityRow.addView(smallBtn("Battery", "#263042") {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e: Exception) {
                toast("Open Settings -> Battery manually")
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(8, 0, 0, 0)
            }
            setPadding(18, 8, 18, 8)
        })
        serverCard.addView(securityRow)
        box.addView(serverCard)

        // Card 2: LLM Engine
        val engineCard = makeCard()
        engineCard.addView(sectionTitle("[ LLM ENGINE (2B–4B) ]"))

        modelFileLabel = TextView(this).apply {
            text = "Model: No file selected"
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
            setPadding(0, 4, 0, 8)
        }
        engineCard.addView(modelFileLabel)

        val modelPickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        modelPickRow.addView(smallBtn("Pick Local Model", "#2563EB") { showModelPickerDialog() }, weightedParams(8))
        modelPickRow.addView(smallBtn("Browse SAF", "#263042") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            filePickerLauncher.launch(intent)
        }, weightedParams(0))
        engineCard.addView(modelPickRow)

        engineCard.addView(TextView(this).apply {
            text = "Folder: /sdcard/Download/llm-server/models/ (zero-copy)"
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#64748B"))
            setPadding(0, 6, 0, 10)
        })

        // Mode row
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, 8) }
        modeRealPill = pillButton("REAL (.litertlm)") { setMockMode(false) }
        modeMockPill = pillButton("MOCK (test)") { setMockMode(true) }
        modeRow.addView(modeRealPill, weightedParams(8))
        modeRow.addView(modeMockPill, weightedParams(0))
        engineCard.addView(modeRow)

        // Backend row
        val bkRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, 8) }
        backendCpuPill = pillButton("CPU") { setBackend(InferenceBackend.CPU) }
        backendGpuPill = pillButton("GPU") { setBackend(InferenceBackend.GPU) }
        backendNpuPill = pillButton("NPU") { setBackend(InferenceBackend.NPU) }
        bkRow.addView(backendCpuPill, weightedParams(6))
        bkRow.addView(backendGpuPill, weightedParams(6))
        bkRow.addView(backendNpuPill, weightedParams(0))
        engineCard.addView(bkRow)

        // CTX row
        val ctxRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, 10) }
        val ctxMap = linkedMapOf<Int, Button>()
        val ctxValues = listOf(1024, 2048, 4096, 8192)
        ctxValues.forEachIndexed { idx, ctx ->
            val btn = pillButton("CTX ${ctx / 1024}K") { setCtx(ctx) }
            ctxMap[ctx] = btn
            ctxRow.addView(btn, weightedParams(if (idx == ctxValues.lastIndex) 0 else 6))
        }
        ctxPills = ctxMap
        engineCard.addView(ctxRow)

        engineCard.addView(TextView(this).apply {
            text = "Auto-load LLM on server start:"
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, 0, 4)
        })
        val autoLoadRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, 10) }
        autoLoadOffPill = pillButton("Auto-load: OFF") { setAutoLoadOnStart(false) }
        autoLoadOnPill = pillButton("Auto-load: ON") { setAutoLoadOnStart(true) }
        autoLoadRow.addView(autoLoadOffPill, weightedParams(8))
        autoLoadRow.addView(autoLoadOnPill, weightedParams(0))
        engineCard.addView(autoLoadRow)

        ramAuditLabel = TextView(this).apply {
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, 0, 10)
        }
        engineCard.addView(ramAuditLabel)

        val loadRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        loadModelBtn = smallBtn("LOAD MODEL", "#15803D") { loadSelectedModel() }
        unloadModelBtn = smallBtn("UNLOAD", "#991B1B") {
            ModelManager.unloadActiveModel()
            refreshDynamicUi()
            toast("Model unloaded (GPU cache preserved)")
        }
        loadRow.addView(loadModelBtn, weightedParams(8))
        loadRow.addView(unloadModelBtn, weightedParams(0))
        engineCard.addView(loadRow)

        val cacheRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 12, 0, 0)
        }
        cacheStatusLabel = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#94A3B8"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        cacheRow.addView(cacheStatusLabel)
        cacheRow.addView(smallBtn("Clear Cache", "#374151") {
            val res = ModelManager.clearGpuCache(this)
            refreshDynamicUi()
            toast("Cleared ${res.filesDeleted} files (${res.bytesFreed / (1024 * 1024)} MB)")
        }.apply { setPadding(18, 8, 18, 8) })
        engineCard.addView(cacheRow)
        box.addView(engineCard)

        // Card 3: Edge Helpers compact status
        val edgeCard = makeCard()
        edgeCard.addView(sectionTitle("[ EDGE HELPERS ]"))
        edgeSummaryLabel = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#CBD5E1"))
        }
        edgeCard.addView(edgeSummaryLabel)
        box.addView(edgeCard)
    }

    private fun buildLogsTab() {
        logsScrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT)
            visibility = View.GONE
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        logsScrollView.addView(box)

        val topRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, 8) }
        topRow.addView(smallBtn("Copy Logs", "#263042") {
            copyToClipboard("Server logs", fullSystemConsole.getText())
            toast("Logs copied")
        }, weightedParams(8))
        topRow.addView(smallBtn("Clear Logs", "#991B1B") {
            ServerConsole.clear()
            refreshLogsView()
        }, weightedParams(0))
        box.addView(topRow)

        val filterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, 10) }
        filterAllBtn = pillButton("ALL") { setLogsFilter("ALL") }
        filterServerBtn = pillButton("SERVER") { setLogsFilter("SERVER") }
        filterEngineBtn = pillButton("ENGINE") { setLogsFilter("ENGINE") }
        filterUiBtn = pillButton("UI") { setLogsFilter("UI") }
        filterRow.addView(filterAllBtn, weightedParams(6))
        filterRow.addView(filterServerBtn, weightedParams(6))
        filterRow.addView(filterEngineBtn, weightedParams(6))
        filterRow.addView(filterUiBtn, weightedParams(0))
        box.addView(filterRow)

        fullSystemConsole = CollapsibleLogConsole(this, "System Console:")
        box.addView(fullSystemConsole)
        setLogsFilter("ALL")
    }

    // --- Actions & State Sync ---

    private fun loadPersistedSettings() {
        val p = prefs()
        AdminPinStore.pin = p.getString("admin_pin", AdminPinStore.DEFAULT_PIN)
            ?.trim()?.ifEmpty { AdminPinStore.DEFAULT_PIN } ?: AdminPinStore.DEFAULT_PIN
        ApiKeyStore.apiKey = p.getString("api_key", null)?.trim()?.ifEmpty { null }

        selectedBindingInterface = ""
        setInterfaceBinding(p.getString("selected_interface", "All") ?: "All")

        val isMock = p.getBoolean("is_mock_engine", false)
        setMockMode(isMock)

        val savedBackend = when (p.getString("selected_backend", null)?.uppercase()) {
            "CPU" -> InferenceBackend.CPU
            "NPU" -> InferenceBackend.NPU
            "GPU" -> InferenceBackend.GPU
            else -> if (p.getBoolean("is_gpu_backend", true)) InferenceBackend.GPU else InferenceBackend.CPU
        }
        setBackend(savedBackend)

        val savedCtx = p.getInt("max_num_tokens", ModelManager.DEFAULT_MAX_NUM_TOKENS)
            .let { if (it in listOf(1024, 2048, 4096, 8192)) it else ModelManager.DEFAULT_MAX_NUM_TOKENS }
        setCtx(savedCtx)

        setAutoLoadOnStart(p.getBoolean(LlmServerService.PREF_AUTO_LOAD_MODEL_ON_START, false))

        val path = p.getString("selected_model_path", null)
        if (path != null && File(path).exists()) {
            applySelectedModel(File(path))
        } else {
            val first = ModelManager.listLocalModels().firstOrNull()
            if (first != null) applySelectedModel(first) else updateModelAuditText()
        }
    }

    private fun applySelectedModel(file: File) {
        selectedModelPath = file.absolutePath
        selectedModelName = file.name
        val mb = file.length() / (1024 * 1024)
        modelFileLabel.text = "Model: ${file.name} ($mb MB)"
        modelFileLabel.setTextColor(Color.parseColor("#00E676"))
        prefs().edit()
            .putString("selected_model_path", file.absolutePath)
            .putString("selected_model_name", file.name)
            .apply()
        updateModelAuditText()
    }

    private fun showModelPickerDialog() {
        val models = ModelManager.listLocalModels()
        if (models.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("No .litertlm models found")
                .setMessage("Copy your .litertlm files to:\n${ModelManager.getModelsDirectory().absolutePath}\n\nOr use MOCK mode to test the server and Web UI right away.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val labels = models.map { "${it.name} (${it.length() / (1024 * 1024)} MB)" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select .litertlm model")
            .setItems(labels) { _, idx -> applySelectedModel(models[idx]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun loadSelectedModel() {
        if (!isMockEngineSelected && selectedModelPath.isNullOrBlank()) {
            toast("Select a .litertlm model or switch to MOCK")
            return
        }
        if (ModelManager.isLoading) return

        loadModelBtn.isEnabled = false
        loadModelBtn.text = "LOADING..."
        uiScope.launch {
            try {
                ModelManager.loadModel(
                    modelPath = selectedModelPath,
                    useMock = isMockEngineSelected,
                    backend = selectedBackend,
                    maxNumTokens = selectedMaxNumTokens,
                    context = this@MainActivity
                )
                toast("Model loaded (${ModelManager.activeBackend.name}, CTX ${selectedMaxNumTokens / 1024}K)")
            } catch (e: Exception) {
                toast("Load failed: ${e.message}")
            } finally {
                loadModelBtn.isEnabled = true
                loadModelBtn.text = "LOAD MODEL"
                refreshDynamicUi()
            }
        }
    }

    private fun toggleServer() {
        if (LlmServerService.isServiceRunning) {
            stopService(Intent(this, LlmServerService::class.java))
        } else {
            val host = if (selectedBindingInterface == "Wi-Fi") getWifiIpAddress() else "0.0.0.0"
            val intent = Intent(this, LlmServerService::class.java).apply {
                putExtra("EXTRA_BIND_HOST", host)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
        }
        refreshDynamicUi()
    }

    private fun setInterfaceBinding(mode: String) {
        if (selectedBindingInterface == mode) return
        selectedBindingInterface = mode
        prefs().edit().putString("selected_interface", mode).apply()
        stylePill(wifiPill, mode == "Wi-Fi")
        stylePill(allPill, mode == "All")
        refreshDynamicUi()
    }

    private fun setMockMode(mock: Boolean) {
        isMockEngineSelected = mock
        prefs().edit().putBoolean("is_mock_engine", mock).apply()
        stylePill(modeRealPill, !mock)
        stylePill(modeMockPill, mock)
        updateModelAuditText()
    }

    private fun setBackend(backend: InferenceBackend) {
        selectedBackend = backend
        prefs().edit()
            .putString("selected_backend", backend.name)
            .putBoolean("is_gpu_backend", backend == InferenceBackend.GPU)
            .apply()
        stylePill(backendCpuPill, backend == InferenceBackend.CPU)
        stylePill(backendGpuPill, backend == InferenceBackend.GPU)
        stylePill(backendNpuPill, backend == InferenceBackend.NPU)
        updateModelAuditText()
    }

    private fun setCtx(ctx: Int) {
        selectedMaxNumTokens = ctx
        prefs().edit().putInt("max_num_tokens", ctx).apply()
        ctxPills.forEach { (k, btn) -> stylePill(btn, k == ctx) }
        updateModelAuditText()
    }

    private fun setAutoLoadOnStart(enabled: Boolean) {
        autoLoadOnStart = enabled
        prefs().edit().putBoolean(LlmServerService.PREF_AUTO_LOAD_MODEL_ON_START, enabled).apply()
        if (::autoLoadOffPill.isInitialized) stylePill(autoLoadOffPill, !enabled)
        if (::autoLoadOnPill.isInitialized) stylePill(autoLoadOnPill, enabled)
    }

    private fun updateModelAuditText() {
        if (!::ramAuditLabel.isInitialized) return
        if (isMockEngineSelected) {
            ramAuditLabel.text = "Mock mode: instant start, zero RAM."
            ramAuditLabel.setTextColor(Color.parseColor("#94A3B8"))
            return
        }
        val file = selectedModelPath?.let { File(it) }
        val audit = ModelManager.auditModelFeasibility(this, file, selectedMaxNumTokens, selectedBackend)
        ramAuditLabel.text = "${audit.recommendation} (Free: ${audit.currentAvailRamMb} MB)"
        ramAuditLabel.setTextColor(
            when (audit.level) {
                FeasibilityLevel.SAFE -> Color.parseColor("#00E676")
                FeasibilityLevel.TIGHT -> Color.parseColor("#FFB300")
                FeasibilityLevel.CRITICAL_OOM_RISK -> Color.parseColor("#FF5252")
            }
        )
    }

    private fun refreshDynamicUi() {
        statusIsland.update(
            serverRunning = LlmServerService.isServiceRunning,
            bindHost = LlmServerService.activeBindHost,
            modelLoaded = ModelManager.isModelLoaded,
            isMock = ModelManager.isMockMode,
            modelName = ModelManager.activeModelName,
            modelLoading = ModelManager.isLoading,
            backendName = ModelManager.activeBackend.name,
            maxNumTokens = ModelManager.activeMaxNumTokens
        )

        val running = LlmServerService.isServiceRunning
        toggleServerBtn.text = if (running) "STOP SERVER" else "START SERVER"
        toggleServerBtn.setBackgroundColor(Color.parseColor(if (running) "#B91C1C" else "#15803D"))
        val uiState = WebUiManager.getInstalledManifest(this)?.let { "v${it.version}" } ?: "Bootstrap (open to download)"
        webUiUrlLabel.text = "Web UI: ${currentWebUiUrl()} [$uiState]"

        val apiTag = if (ApiKeyStore.isEnabled) " · API Key: ON" else " · API Key: OFF"
        pinLabel.text = "LAN PIN: ${AdminPinStore.pin}$apiTag"

        val cacheMb = ModelManager.getGpuCacheSizeBytes(this) / (1024.0 * 1024.0)
        cacheStatusLabel.text = "GPU Cache (1-model slot): %.1f MB".format(cacheMb)

        loadModelBtn.setVisualEnabled(!ModelManager.isLoading)
        unloadModelBtn.setVisualEnabled(ModelManager.isModelLoaded && !ModelManager.isLoading)
        autoLoadOnStart = prefs().getBoolean(LlmServerService.PREF_AUTO_LOAD_MODEL_ON_START, false)
        if (::autoLoadOffPill.isInitialized) stylePill(autoLoadOffPill, !autoLoadOnStart)
        if (::autoLoadOnPill.isInitialized) stylePill(autoLoadOnPill, autoLoadOnStart)

        val embText = if (OnnxEmbeddingEngine.isLoaded) {
            "${OnnxEmbeddingEngine.activeModelName} (${OnnxEmbeddingEngine.embeddingDimension}d)"
        } else {
            "Unloaded"
        }
        val nerText = if (OnnxNerEngine.isLoaded) {
            "Hybrid (Rules + ${OnnxNerEngine.activeModelName})"
        } else {
            "Rules (CF, P.IVA, IBAN, Email, Phone)"
        }
        val rerankText = if (OnnxRerankerEngine.isLoaded) OnnxRerankerEngine.activeModelName else "Unloaded"
        edgeSummaryLabel.text = "PII Anonymizer: $nerText\nEmbeddings: $embText | Reranker: $rerankText\nVoice TTS & ML Kit OCR: ready (/v1/audio/speech, /v1/ocr)"
    }

    private fun showPinDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "New PIN (min 4 digits)"
            setText(AdminPinStore.pin)
        }
        AlertDialog.Builder(this)
            .setTitle("LAN Admin PIN (Web UI)")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                try {
                    val newPin = AdminPinStore.validatePinFormat(input.text.toString())
                    AdminPinStore.pin = newPin
                    prefs().edit().putString("admin_pin", newPin).apply()
                    refreshDynamicUi()
                    toast("PIN updated")
                } catch (e: Exception) {
                    toast(e.message ?: "Invalid PIN")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showApiKeyDialog() {
        val input = EditText(this).apply {
            hint = "Blank = open access on LAN"
            setText(ApiKeyStore.apiKey ?: "")
        }
        AlertDialog.Builder(this)
            .setTitle("Optional API Bearer Key (/v1/*)")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val key = input.text.toString().trim().ifEmpty { null }
                ApiKeyStore.apiKey = key
                prefs().edit().putString("api_key", key).apply()
                refreshDynamicUi()
                toast(if (key == null) "API Key removed" else "API Key saved")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun switchTab(idx: Int) {
        controlScrollView.visibility = if (idx == 0) View.VISIBLE else View.GONE
        logsScrollView.visibility = if (idx == 1) View.VISIBLE else View.GONE
        controlTabBtn.setBackgroundColor(Color.parseColor(if (idx == 0) "#2563EB" else "#1E222B"))
        controlTabBtn.setTextColor(Color.parseColor(if (idx == 0) "#FFFFFF" else "#8B94A5"))
        logsTabBtn.setBackgroundColor(Color.parseColor(if (idx == 1) "#2563EB" else "#1E222B"))
        logsTabBtn.setTextColor(Color.parseColor(if (idx == 1) "#FFFFFF" else "#8B94A5"))
        if (idx == 1) refreshLogsView()
    }

    private fun setLogsFilter(filter: String) {
        activeLogFilter = filter
        stylePill(filterAllBtn, filter == "ALL")
        stylePill(filterServerBtn, filter == "SERVER")
        stylePill(filterEngineBtn, filter == "ENGINE")
        stylePill(filterUiBtn, filter == "UI")
        refreshLogsView()
    }

    private fun refreshLogsView() {
        if (!::fullSystemConsole.isInitialized) return
        val cat = when (activeLogFilter) {
            "SERVER" -> LogCategory.SERVER
            "ENGINE" -> LogCategory.ENGINE
            "UI" -> LogCategory.UI
            else -> null
        }
        val text = ServerConsole.getLogs(cat).joinToString("\n") { it.toFormattedString() }
        fullSystemConsole.setText(text)
    }

    // --- Helpers ---

    private fun currentWebUiUrl(): String {
        val ip = getWifiIpAddress()
        return "http://$ip:8080/ui"
    }

    private fun getWifiIpAddress(): String {
        try {
            val interfaces = java.util.Collections.list(NetworkInterface.getNetworkInterfaces())
            for (ni in interfaces) {
                val name = ni.name.lowercase()
                if (name.contains("wlan") || name.contains("ap") || name.contains("eth")) {
                    for (addr in java.util.Collections.list(ni.inetAddresses)) {
                        if (!addr.isLoopbackAddress && addr is Inet4Address) {
                            return addr.hostAddress ?: "127.0.0.1"
                        }
                    }
                }
            }
            for (ni in interfaces) {
                val name = ni.name.lowercase()
                val isMobile = name.contains("rmnet") || name.contains("ccmni") || name.contains("wwan")
                if (!isMobile && !ni.isLoopback) {
                    for (addr in java.util.Collections.list(ni.inetAddresses)) {
                        if (!addr.isLoopbackAddress && addr is Inet4Address) {
                            return addr.hostAddress ?: "127.0.0.1"
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return "127.0.0.1"
    }

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24, 20, 24, 20)
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#171A21"))
            cornerRadius = 10f
            setStroke(1, Color.parseColor("#2A303C"))
        }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, 0, 0, 14)
        }
    }

    private fun sectionTitle(txt: String): TextView = TextView(this).apply {
        text = txt
        textSize = 11.5f
        typeface = Typeface.MONOSPACE
        setTextColor(Color.parseColor("#94A3B8"))
        setPadding(0, 0, 0, 10)
    }

    private fun pillButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 10.5f
        typeface = Typeface.MONOSPACE
        setOnClickListener { onClick() }
    }

    private fun smallBtn(label: String, colorHex: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 11f
        typeface = Typeface.MONOSPACE
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor(colorHex))
        setOnClickListener { onClick() }
    }

    private fun stylePill(btn: Button, selected: Boolean) {
        btn.setBackgroundColor(Color.parseColor(if (selected) "#2563EB" else "#1E222B"))
        btn.setTextColor(Color.parseColor(if (selected) "#FFFFFF" else "#8B94A5"))
    }

    private fun weightedParams(rightMargin: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(0, 0, rightMargin, 0)
        }

    private fun copyToClipboard(label: String, value: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun hasNotificationPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else true

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
        }
    }

    private fun hasStoragePermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }

    private fun requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                })
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), 102)
        }
    }
}
