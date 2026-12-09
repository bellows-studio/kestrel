package com.darksh3ep.kestrel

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

    /** Start logic: text model, vision model and vision projector are all required. The service reads the three paths. */
    private fun tryStart() {
        val missing = Slot.values().filter { slotFile(it) == null }
        if (missing.isNotEmpty()) {
            toast("The server needs all three files. Still missing: ${missing.joinToString(", ") { it.title }}")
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
        tvVision.text = label(Slot.VISION, "No vision model imported")
        tvMmproj.text = label(Slot.MMPROJ, "No vision projector imported")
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
}
