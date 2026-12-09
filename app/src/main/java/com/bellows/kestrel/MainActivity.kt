package com.bellows.kestrel

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File

class MainActivity : AppCompatActivity() {

    /** The three files the server can use. Each slot keeps exactly one file in its own folder. */
    private enum class Slot(val dir: String, val prefKey: String, val title: String) {
        TEXT("models", "model_path", "model"),
        VISION("models/vision", "vision_path", "vision model"),
        MMPROJ("models/mmproj", "mmproj_path", "vision projector")
    }

    private lateinit var tvModel: TextView
    private lateinit var tvUrl: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnImport: Button
    private lateinit var tvVision: TextView
    private lateinit var btnImportVision: Button
    private lateinit var tvMmproj: TextView
    private lateinit var btnImportMmproj: Button
    private lateinit var btnGpu: Button
    private lateinit var btnServer: Button
    private lateinit var spFormat: Spinner
    private lateinit var tvUpdateVersion: TextView
    private lateinit var tvUpdateStatus: TextView
    private lateinit var btnCheckUpdates: Button
    private lateinit var btnInstallUpdate: Button
    private lateinit var pbUpdate: android.widget.ProgressBar

    private val updatePrefs by lazy { getSharedPreferences("updater", Context.MODE_PRIVATE) }
    @Volatile
    private var updateBusy = false
    private var pendingUpdate: UpdateInfo? = null

    private val prefs by lazy { getSharedPreferences("kestrel", Context.MODE_PRIVATE) }
    private val ui = Handler(Looper.getMainLooper())

    @Volatile
    private var importMsg: String? = null
    private var notifAsked = false

    // Storage Access Framework: pick a .gguf (no registered MIME type, so allow everything).
    private val pickModel = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // The slot is kept in prefs so it survives the app being recreated while the picker is open.
            val slot = Slot.values().firstOrNull { it.name == prefs.getString("picking_slot", null) } ?: Slot.TEXT
            importFile(slot, uri)
        }
    }
    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        tryStart()
    }
    private val overlayLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        tryStart()
    }

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        tvModel = findViewById(R.id.tvModel)
        tvUrl = findViewById(R.id.tvUrl)
        tvStatus = findViewById(R.id.tvStatus)
        btnImport = findViewById(R.id.btnImport)
        tvVision = findViewById(R.id.tvVision)
        btnImportVision = findViewById(R.id.btnImportVision)
        tvMmproj = findViewById(R.id.tvMmproj)
        btnImportMmproj = findViewById(R.id.btnImportMmproj)
        btnGpu = findViewById(R.id.btnGpu)
        btnServer = findViewById(R.id.btnServer)
        spFormat = findViewById(R.id.spFormat)

        val formats = ChatFormat.values()
        spFormat.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, formats.map { it.label }
        )
        spFormat.setSelection(formats.indexOf(ChatFormat.from(prefs.getString("format", null))))
        spFormat.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                prefs.edit().putString("format", formats[pos].name).apply()
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        btnImport.setOnClickListener { pick(Slot.TEXT) }
        btnImportVision.setOnClickListener { pick(Slot.VISION) }
        btnImportMmproj.setOnClickListener { pick(Slot.MMPROJ) }
        btnGpu.setOnClickListener {
            prefs.edit().putBoolean("force_gpu", !prefs.getBoolean("force_gpu", false)).apply()
            refresh()
        }
        btnServer.setOnClickListener {
            if (KestrelService.running) {
                startService(
                    Intent(this, KestrelService::class.java).setAction(KestrelService.ACTION_STOP)
                )
                ui.postDelayed({ refresh() }, 400)
            } else {
                tryStart()
            }
        }

        // ---------- updates card ----------
        tvUpdateVersion = findViewById(R.id.tvUpdateVersion)
        tvUpdateStatus = findViewById(R.id.tvUpdateStatus)
        btnCheckUpdates = findViewById(R.id.btnCheckUpdates)
        btnInstallUpdate = findViewById(R.id.btnInstallUpdate)
        pbUpdate = findViewById(R.id.pbUpdate)
        tvUpdateVersion.text = "Current: v" + versionName()
        btnCheckUpdates.setOnClickListener { checkUpdates(userInitiated = true) }
        btnInstallUpdate.setOnClickListener { installUpdate() }
        autoCheckUpdates()
    }

    override fun onResume() {
        super.onResume()
        ui.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(ticker)
    }

    private fun pick(slot: Slot) {
        prefs.edit().putString("picking_slot", slot.name).apply()
        pickModel.launch(arrayOf("*/*"))
    }

    private fun slotFile(slot: Slot): File? =
        prefs.getString(slot.prefKey, null)?.let { File(it) }?.takeIf { it.exists() }

    /** Start logic: only the text model is required; vision model + projector are optional (ADR-0002). The service reads the three paths. */
    private fun tryStart() {
        if (slotFile(Slot.TEXT) == null) {
            toast("Import a text model first. (Vision model and projector are optional.)")
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && !notifAsked &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifAsked = true
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (!Settings.canDrawOverlays(this) && !prefs.getBoolean("overlay_asked", false)) {
            prefs.edit().putBoolean("overlay_asked", true).apply()
            toast("Allow \"Display over other apps\" to show the floating bubble")
            overlayLauncher.launch(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }
        ContextCompat.startForegroundService(this, Intent(this, KestrelService::class.java))
        ui.postDelayed({ refresh() }, 400)
    }

    private fun refresh() {
        val running = KestrelService.running
        val importing = importMsg

        fun label(slot: Slot, empty: String): String {
            val f = slotFile(slot)
            return if (f != null) "${f.name}  (${mb(f.length())})" else empty
        }
        tvModel.text = importing ?: label(Slot.TEXT, "No model imported yet")
        tvVision.text = label(Slot.VISION, "No vision model (optional)")
        tvMmproj.text = label(Slot.MMPROJ, "No vision projector (optional)")
        val canImport = importing == null && !running
        btnImport.isEnabled = canImport
        btnImportVision.isEnabled = canImport
        btnImportMmproj.isEnabled = canImport
        btnGpu.isEnabled = !running
        btnGpu.text = if (prefs.getBoolean("force_gpu", false)) "Force GPU inference: ON" else "Force GPU inference: OFF"
        btnServer.isEnabled = importing == null
        btnServer.text = if (running) "Stop server" else "Start server"

        val ip = NetUtil.localIp()
        tvUrl.text = if (ip != null) "http://$ip:${KestrelService.PORT}" else "No network connection"
        tvStatus.text = if (running) "Running · ${LlamaEngine.message}" else "Server stopped"
    }

    // ---------- model import ----------

    private fun importFile(slot: Slot, uri: Uri) {
        if (importMsg != null) return
        val name = displayName(uri).replace(Regex("[^A-Za-z0-9._-]"), "_")
        val total = displaySize(uri)
        importMsg = "Importing $name…"
        refresh()

        Thread {
            var message = ""
            val dir = File(filesDir, slot.dir).apply { mkdirs() }
            val part = File(dir, "import.part")
            try {
                contentResolver.openInputStream(uri)!!.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(1 shl 20)
                        var done = 0L
                        var n = 0
                        var last = 0L
                        while (input.read(buf).also { n = it } > 0) {
                            out.write(buf, 0, n)
                            done += n
                            val now = SystemClock.elapsedRealtime()
                            if (now - last > 500) {
                                last = now
                                importMsg = "Importing $name… ${mb(done)}" +
                                    (if (total > 0) " / ${mb(total)}" else "")
                            }
                        }
                    }
                }
                val magic = part.inputStream().use {
                    val b = ByteArray(4)
                    it.read(b)
                    String(b, Charsets.US_ASCII)
                }
                if (magic != "GGUF") {
                    part.delete()
                    message = "That file is not a GGUF file."
                } else {
                    dir.listFiles()?.filter { it.isFile && it.name != part.name }?.forEach { it.delete() }
                    val dest = File(dir, if (name.endsWith(".gguf", true)) name else "$name.gguf")
                    part.renameTo(dest)
                    prefs.edit().putString(slot.prefKey, dest.absolutePath).apply()
                    message = "Imported ${slot.title}: ${dest.name}"
                }
            } catch (e: Exception) {
                part.delete()
                message = "Import failed: ${e.message}"
            }
            ui.post {
                importMsg = null
                toast(message)
                refresh()
            }
        }.start()
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) c.getString(i)?.let { return it }
        }
        return "model.gguf"
    }

    private fun displaySize(uri: Uri): Long {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.SIZE)
            if (i >= 0 && c.moveToFirst() && !c.isNull(i)) return c.getLong(i)
        }
        return -1L
    }

    private fun mb(bytes: Long): String =
        if (bytes >= 1L shl 30) String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024))
        else String.format("%d MB", bytes shr 20)

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    // ---------- updates ----------

    private fun versionName(): String = try {
        @Suppress("DEPRECATION")
        val p = packageManager.getPackageInfo(packageName, 0)
        p.versionName ?: "?"
    } catch (_: Exception) { "?" }

    private fun autoCheckUpdates() {
        val last = updatePrefs.getLong("last_check", 0L)
        if (System.currentTimeMillis() - last > 24L * 60 * 60 * 1000) checkUpdates(userInitiated = false)
    }

    private fun checkUpdates(userInitiated: Boolean) {
        if (updateBusy) return
        updateBusy = true
        if (userInitiated) {
            tvUpdateStatus.text = "Checking for updates…"
            tvUpdateStatus.visibility = View.VISIBLE
            btnCheckUpdates.isEnabled = false
        }
        val current = versionName()
        Thread {
            val info = Updater.checkForUpdate(current)
            updatePrefs.edit().putLong("last_check", System.currentTimeMillis()).apply()
            ui.post {
                updateBusy = false
                btnCheckUpdates.isEnabled = true
                if (info != null) {
                    pendingUpdate = info
                    val mb = if (info.apkSizeBytes > 0) " · %.1f MB".format(info.apkSizeBytes / 1_048_576.0) else ""
                    val notes = info.notes.split("\n").map { it.trim() }.filter { it.isNotEmpty() }.take(3)
                    tvUpdateStatus.text = "v" + info.version + " available" + mb +
                        (if (notes.isEmpty()) "" else "\n" + notes.joinToString("\n"))
                    tvUpdateStatus.visibility = View.VISIBLE
                    btnInstallUpdate.visibility = View.VISIBLE
                } else if (userInitiated) {
                    tvUpdateStatus.text = "You're up to date (v" + current + ") — or couldn't reach GitHub"
                    tvUpdateStatus.visibility = View.VISIBLE
                    btnInstallUpdate.visibility = View.GONE
                }
            }
        }.start()
    }

    private fun installUpdate() {
        val info = pendingUpdate ?: return
        if (updateBusy) return
        updateBusy = true
        btnInstallUpdate.isEnabled = false
        btnCheckUpdates.isEnabled = false
        try {
            val dir = File(cacheDir, "updater").apply { mkdirs() }
            val apk = File(dir, "Kestrel-" + info.version + ".apk")
            pbUpdate.progress = 0
            pbUpdate.visibility = View.VISIBLE
            tvUpdateStatus.text = "Downloading…"
            tvUpdateStatus.visibility = View.VISIBLE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                updateBusy = false
                btnInstallUpdate.isEnabled = true
                pbUpdate.visibility = View.GONE
                Toast.makeText(this, "Allow Kestrel to install apps, then tap again", Toast.LENGTH_LONG).show()
                startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + packageName))
                )
                return
            }
            Thread {
                val ok = Updater.download(apk, info.apkUrl) { percent -> ui.post { pbUpdate.progress = percent } }
                ui.post {
                    updateBusy = false
                    btnInstallUpdate.isEnabled = true
                    btnCheckUpdates.isEnabled = true
                    pbUpdate.visibility = View.GONE
                    if (ok && apk.length() > 0) {
                        tvUpdateStatus.text = "Downloaded — opening the installer…"
                        try {
                            FileProvider.getUriForFile(this, packageName + ".fileprovider", apk)
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(
                                    FileProvider.getUriForFile(this@MainActivity, packageName + ".fileprovider", apk),
                                    "application/vnd.android.package-archive"
                                )
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            startActivity(intent)
                        } catch (e: Exception) {
                            tvUpdateStatus.text = "Couldn't open the installer: " + (e.message ?: "unknown error")
                        }
                    } else {
                        tvUpdateStatus.text = "Download failed — check the connection and try again"
                    }
                }
            }.start()
        } catch (e: Exception) {
            updateBusy = false
            btnInstallUpdate.isEnabled = true
            btnCheckUpdates.isEnabled = true
            pbUpdate.visibility = View.GONE
            tvUpdateStatus.text = "Couldn't start the download: " + (e.message ?: "unknown error")
        }
    }
}
