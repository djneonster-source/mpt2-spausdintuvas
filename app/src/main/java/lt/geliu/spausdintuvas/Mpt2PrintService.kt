package lt.geliu.spausdintuvas

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import android.provider.Settings
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors

// ============================================================================
// BENDRI NUSTATYMAI
// ============================================================================
object PrinterPrefs {
    const val PREFS_NAME = "mpt2_clean_printer_prefs"
    const val KEY_PRINTER_MAC = "printer_mac"
    const val KEY_PRINTER_NAME = "printer_name"
    const val KEY_KEEP_ALIVE = "keep_alive_enabled"

    fun getMac(context: Context): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PRINTER_MAC, null)

    fun getName(context: Context): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PRINTER_NAME, null)

    fun isKeepAlive(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_KEEP_ALIVE, false)

    fun setKeepAlive(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_KEEP_ALIVE, enabled)
            .apply()
    }
}

// ============================================================================
// 1. PAGRINDINIS EKRANAS (PRINTERIO PASIRINKIMAS, RYŠIO PALAIKYMAS, DALINIMASIS)
// ============================================================================
class MainActivity : Activity() {

    private val REQ_PERMS = 101

    private lateinit var statusText: TextView
    private lateinit var btnKeepAlive: Button
    private lateinit var deviceListView: ListView
    private val pairedDevices = mutableListOf<BluetoothDevice>()
    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        ensurePermissions()

        if (intent?.action == Intent.ACTION_SEND) {
            handleIncomingShare(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        updateStatusLabel()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.action == Intent.ACTION_SEND) {
            handleIncomingShare(intent)
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 48, 40, 40)
            setBackgroundColor(Color.parseColor("#F5F7F6"))
        }

        val title = TextView(this).apply {
            text = "MPT-II 58 mm Spausdintuvas"
            textSize = 20f
            setTextColor(Color.parseColor("#065F46"))
            setPadding(0, 0, 0, 12)
        }
        root.addView(title)

        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.DKGRAY)
            setPadding(0, 0, 0, 20)
        }
        root.addView(statusText)

        btnKeepAlive = Button(this).apply {
            setOnClickListener { toggleKeepAlive() }
        }
        root.addView(btnKeepAlive, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = 16 })

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 20)
        }

        val btnTest = Button(this).apply {
            text = "Spausdinti testą"
            setOnClickListener { runTestPrint() }
        }

        val btnSettings = Button(this).apply {
            text = "Spausdinimo nustatymai"
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_PRINT_SETTINGS))
                } catch (e: Exception) {
                    toast("Atidarykite: Nustatymai -> Spausdinimas")
                }
            }
        }

        btnRow.addView(btnTest)
        btnRow.addView(btnSettings)
        root.addView(btnRow)

        val listLabel = TextView(this).apply {
            text = "Suporuoti Bluetooth įrenginiai (spustelėkite MPT-II):"
            textSize = 13f
            setTextColor(Color.parseColor("#374151"))
            setPadding(0, 12, 0, 12)
        }
        root.addView(listLabel)

        deviceListView = ListView(this).apply {
            setBackgroundColor(Color.WHITE)
            setOnItemClickListener { _, _, position, _ ->
                if (position in pairedDevices.indices) {
                    saveSelectedDevice(pairedDevices[position])
                }
            }
        }
        root.addView(deviceListView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
        updateStatusLabel()
    }

    private fun ensurePermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
            needed.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQ_PERMS)
            return
        }
        loadPairedDevices()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            loadPairedDevices()
        }
    }

    @SuppressLint("MissingPermission")
    private fun loadPairedDevices() {
        try {
            val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val adapter: BluetoothAdapter? = btManager.adapter
            if (adapter == null || !adapter.isEnabled) {
                statusText.text = "Įjunkite Bluetooth telefone ir atidarykite programėlę dar kartą."
                return
            }

            pairedDevices.clear()
            val bonded = adapter.bondedDevices ?: emptySet()
            pairedDevices.addAll(bonded.sortedByDescending {
                val n = it.name ?: ""
                n.contains("MPT", true) || n.contains("MTP", true) || n.contains("Printer", true)
            })

            val labels = pairedDevices.map { "${it.name ?: "Be pavadinimo"}\n${it.address}" }
            deviceListView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
            updateStatusLabel()
        } catch (e: Exception) {
            statusText.text = "Klaida nuskaitant Bluetooth: ${e.message}"
        }
    }

    @SuppressLint("MissingPermission")
    private fun saveSelectedDevice(device: BluetoothDevice) {
        getSharedPreferences(PrinterPrefs.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(PrinterPrefs.KEY_PRINTER_MAC, device.address)
            .putString(PrinterPrefs.KEY_PRINTER_NAME, device.name ?: device.address)
            .apply()
        EscPosBluetoothPrinter.disconnect()
        if (PrinterPrefs.isKeepAlive(this)) {
            startKeepAliveService()
        }
        updateStatusLabel()
        toast("Pasirinktas: ${device.name ?: device.address}")
    }

    private fun toggleKeepAlive() {
        val mac = PrinterPrefs.getMac(this)
        if (mac == null) {
            toast("Pirmiausia pasirinkite MPT-II spausdintuvą!")
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            ensurePermissions()
            return
        }

        val currentlyEnabled = PrinterPrefs.isKeepAlive(this)
        if (!currentlyEnabled) {
            PrinterPrefs.setKeepAlive(this, true)
            startKeepAliveService()
            toast("Jungiamasi ir palaikomas ryšys fone...")
        } else {
            PrinterPrefs.setKeepAlive(this, false)
            stopKeepAliveService()
            toast("Nuolatinis ryšys išjungtas.")
        }
        updateStatusLabel()
    }

    private fun startKeepAliveService() {
        val intent = Intent(this, Mpt2KeepAliveService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun stopKeepAliveService() {
        val intent = Intent(this, Mpt2KeepAliveService::class.java).apply {
            action = Mpt2KeepAliveService.ACTION_STOP
        }
        startService(intent)
    }

    private fun updateStatusLabel() {
        val name = PrinterPrefs.getName(this)
        val mac = PrinterPrefs.getMac(this)
        val keepAlive = PrinterPrefs.isKeepAlive(this)
        val connected = EscPosBluetoothPrinter.isConnected()

        btnKeepAlive.text = if (keepAlive) {
            "Nuolatinis ryšys fone: ĮJUNGTAS (spauskite išjungti)"
        } else {
            "Palaikyti ryšį fone (greitam spausdinimui)"
        }
        btnKeepAlive.setBackgroundColor(
            if (keepAlive) Color.parseColor("#059669") else Color.parseColor("#E5E7EB")
        )
        btnKeepAlive.setTextColor(if (keepAlive) Color.WHITE else Color.parseColor("#1F2937"))

        val connState = if (connected) "PRIJUNGTAS" else "laukiama spausdinimo"
        statusText.text = if (mac != null) {
            "Spausdintuvas: $name ($mac)\nBūsena: $connState"
        } else {
            "Spausdintuvas nepasirinktas. Pasirinkite MPT-II iš sąrašo apačioje."
        }
    }

    private fun runTestPrint() {
        val mac = PrinterPrefs.getMac(this)
        if (mac == null) {
            toast("Pirmiausia pasirinkite MPT-II spausdintuvą!")
            return
        }
        toast("Spausdinamas testas...")
        executor.execute {
            try {
                EscPosBluetoothPrinter.printTest(this, mac)
                runOnUiThread {
                    updateStatusLabel()
                    toast("Testas atspausdintas!")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    updateStatusLabel()
                    toast("Klaida: ${e.message}")
                }
            }
        }
    }

    private fun handleIncomingShare(shareIntent: Intent) {
        val mac = PrinterPrefs.getMac(this)
        if (mac == null) {
            toast("Pirmiausia pasirinkite MPT-II spausdintuvą!")
            return
        }
        val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shareIntent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            shareIntent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

        if (uri == null) {
            toast("Nepavyko gauti failo spausdinimui.")
            return
        }

        val mime = shareIntent.type ?: contentResolver.getType(uri) ?: ""
        toast("Siunčiama į MPT-II...")

        executor.execute {
            try {
                if (mime.contains("pdf", ignoreCase = true)) {
                    val tempFile = copyUriToTempFile(uri)
                    try {
                        val pfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
                        pfd.use {
                            EscPosBluetoothPrinter.printPdfDescriptor(this, mac, it)
                        }
                    } finally {
                        tempFile.delete()
                    }
                } else {
                    contentResolver.openInputStream(uri)?.use { input ->
                        val bmp = BitmapFactory.decodeStream(input)
                            ?: throw IllegalStateException("Nepavyko nuskaityti nuotraukos.")
                        EscPosBluetoothPrinter.printBitmap(this, mac, bmp)
                        bmp.recycle()
                    }
                }
                runOnUiThread {
                    toast("Atspausdinta!")
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Spausdinimo klaida: ${e.message}") }
            }
        }
    }

    private fun copyUriToTempFile(uri: Uri): File {
        val file = File.createTempFile("mpt2_share_", ".pdf", cacheDir)
        contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(file).use { output -> input.copyTo(output) }
        }
        return file
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}

// ============================================================================
// 2. FONINĖ TARNYBA, PALAIKANTI NUOLATINĮ BLUETOOTH RYŠĮ SU MPT-II
// ============================================================================
class Mpt2KeepAliveService : Service() {

    companion object {
        const val ACTION_STOP = "lt.geliu.spausdintuvas.ACTION_STOP_KEEP_ALIVE"
        private const val CHANNEL_ID = "mpt2_keep_alive_channel"
        private const val NOTIF_ID = 4201
    }

    private val executor = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            executor.execute { EscPosBluetoothPrinter.disconnect() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val mac = PrinterPrefs.getMac(this)
        if (mac == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            val notif = buildNotification("Palaikomas ryšys su MPT-II (paruošta spausdinti)")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (e: Exception) {
            PrinterPrefs.setKeepAlive(this, false)
            stopSelf()
            return START_NOT_STICKY
        }

        executor.execute {
            try {
                EscPosBluetoothPrinter.connect(this, mac)
            } catch (_: Exception) {
                // Jei spausdintuvas šiuo metu išjungtas, prisijungs automatiškai spausdinimo metu
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!PrinterPrefs.isKeepAlive(this)) {
            executor.execute { EscPosBluetoothPrinter.disconnect() }
        }
    }

    private fun buildNotification(text: String): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MPT-II Bluetooth ryšys",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }

        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, Mpt2KeepAliveService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setContentTitle("MPT-II Spausdintuvas")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(
                Notification.Action.Builder(
                    null, "Atjungti", stopPending
                ).build()
            )
            .build()
    }
}

// ============================================================================
// 3. ANDROID SISTEMOS SPAUSDINIMO TARNYBA (KAIP RAWBT, TIK VISIŠKAI ŠVARI)
// ============================================================================
class Mpt2PrintService : PrintService() {

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession {
        return object : PrinterDiscoverySession() {
            override fun onStartPrinterDiscovery(priorityList: MutableList<PrinterId>) {
                val printerId = generatePrinterId("mpt2_58mm_clean")
                val thermal58 = PrintAttributes.MediaSize(
                    "THERMAL_58MM",
                    "58 mm čekis",
                    2283,
                    11811
                )
                val capabilities = PrinterCapabilitiesInfo.Builder(printerId)
                    .addMediaSize(thermal58, true)
                    .addMediaSize(PrintAttributes.MediaSize.ISO_A4, false)
                    .addResolution(PrintAttributes.Resolution("203dpi", "203 DPI", 203, 203), true)
                    .setColorModes(PrintAttributes.COLOR_MODE_MONOCHROME, PrintAttributes.COLOR_MODE_MONOCHROME)
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                    .build()

                val info = PrinterInfo.Builder(printerId, "MPT-II 58mm (Švarus)", PrinterInfo.STATUS_IDLE)
                    .setCapabilities(capabilities)
                    .build()

                addPrinters(listOf(info))
            }

            override fun onStopPrinterDiscovery() {}
            override fun onValidatePrinters(printerIds: MutableList<PrinterId>) {}
            override fun onStartPrinterStateTracking(printerId: PrinterId) {}
            override fun onStopPrinterStateTracking(printerId: PrinterId) {}
            override fun onDestroy() {}
        }
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        printJob.cancel()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        val mac = PrinterPrefs.getMac(this)

        if (mac == null) {
            printJob.fail("Atidarykite „MPT-II Spausdintuvas“ ir pasirinkite savo spausdintuvą.")
            return
        }

        if (!printJob.start()) return

        val pfd = printJob.document.data
        if (pfd == null) {
            printJob.fail("Nepavyko gauti spausdinamo dokumento.")
            return
        }

        val tempFile = File.createTempFile("mpt2_job_", ".pdf", cacheDir)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                FileOutputStream(tempFile).use { output -> input.copyTo(output) }
            }
        } catch (e: Exception) {
            tempFile.delete()
            printJob.fail("Klaida skaitant dokumentą: ${e.message}")
            return
        }

        executor.execute {
            try {
                ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { fileDesc ->
                    EscPosBluetoothPrinter.printPdfDescriptor(this, mac, fileDesc)
                }
                mainHandler.post {
                    if (!printJob.isCancelled && !printJob.isFailed) {
                        printJob.complete()
                    }
                }
            } catch (e: Exception) {
                val msg = e.message ?: "Nežinoma klaida"
                mainHandler.post {
                    if (!printJob.isCancelled && !printJob.isCompleted) {
                        printJob.fail("Spausdinimo klaida: $msg")
                    }
                }
            } finally {
                tempFile.delete()
            }
        }
    }
}

// ============================================================================
// 4. ESC/POS BLUETOOTH SPAUSDINIMO VARIKLIS (SU NUOLATINIU RYŠIU IR RECONNECT)
// ============================================================================
object EscPosBluetoothPrinter {

    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private const val PRINTER_WIDTH_DOTS = 384
    private const val SLICE_HEIGHT = 48
    private const val CHUNK_SIZE = 512

    private val lock = Any()
    @Volatile private var activeSocket: BluetoothSocket? = null
    @Volatile private var activeMac: String? = null

    fun isConnected(): Boolean = activeSocket?.isConnected == true

    @SuppressLint("MissingPermission")
    fun connect(context: Context, macAddress: String) {
        synchronized(lock) {
            getOrOpenSocketLocked(context, macAddress)
        }
    }

    fun disconnect() {
        synchronized(lock) {
            try { activeSocket?.close() } catch (_: Exception) {}
            activeSocket = null
            activeMac = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun getOrOpenSocketLocked(context: Context, macAddress: String): BluetoothSocket {
        val existing = activeSocket
        if (existing != null && existing.isConnected && activeMac == macAddress) {
            return existing
        }
        try { existing?.close() } catch (_: Exception) {}
        activeSocket = null
        activeMac = null

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = btManager.adapter ?: throw IllegalStateException("Bluetooth nepasiekiamas.")
        if (!adapter.isEnabled) throw IllegalStateException("Bluetooth išjungtas.")

        val device = adapter.getRemoteDevice(macAddress)
        adapter.cancelDiscovery()

        val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
        socket.connect()
        activeSocket = socket
        activeMac = macAddress
        return socket
    }

    private fun runWithConnection(context: Context, macAddress: String, job: (OutputStream) -> Unit) {
        val keepOpen = PrinterPrefs.isKeepAlive(context)
        synchronized(lock) {
            var attempt = 0
            while (true) {
                attempt++
                try {
                    val socket = getOrOpenSocketLocked(context, macAddress)
                    val out = socket.outputStream
                    out.write(byteArrayOf(0x1B, 0x40))
                    out.flush()
                    Thread.sleep(40)

                    job(out)

                    out.flush()
                    if (!keepOpen) {
                        Thread.sleep(1500)
                        try { activeSocket?.close() } catch (_: Exception) {}
                        activeSocket = null
                        activeMac = null
                    } else {
                        Thread.sleep(150)
                    }
                    return
                } catch (e: Exception) {
                    try { activeSocket?.close() } catch (_: Exception) {}
                    activeSocket = null
                    activeMac = null
                    if (attempt >= 2) throw e
                    Thread.sleep(300)
                }
            }
        }
    }

    private fun writeChunked(out: OutputStream, data: ByteArray) {
        var offset = 0
        while (offset < data.size) {
            val len = minOf(CHUNK_SIZE, data.size - offset)
            out.write(data, offset, len)
            out.flush()
            offset += len
            Thread.sleep(15)
        }
    }

    fun printTest(context: Context, macAddress: String) {
        runWithConnection(context, macAddress) { out ->
            out.write("MPT-II 58mm RYSYS VEIKIA!\n".toByteArray(Charsets.UTF_8))
            out.write("Be jokiu reklamu ir uzrasu.\n\n\n\n".toByteArray(Charsets.UTF_8))
        }
    }

    fun printPdfDescriptor(context: Context, macAddress: String, pfd: ParcelFileDescriptor) {
        val renderer = PdfRenderer(pfd)
        try {
            val pages = mutableListOf<Bitmap>()
            for (i in 0 until renderer.pageCount) {
                val page = renderer.openPage(i)
                try {
                    val scale = 3
                    val rawBmp = Bitmap.createBitmap(
                        page.width * scale,
                        page.height * scale,
                        Bitmap.Config.ARGB_8888
                    )
                    val canvas = Canvas(rawBmp)
                    canvas.drawColor(Color.WHITE)
                    page.render(rawBmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    pages.add(rawBmp)
                } finally {
                    page.close()
                }
            }

            try {
                runWithConnection(context, macAddress) { out ->
                    for (bmp in pages) {
                        writeBitmapToStream(out, bmp)
                    }
                    out.write(byteArrayOf(0x1B, 0x64, 0x05))
                }
            } finally {
                pages.forEach { it.recycle() }
            }
        } finally {
            try { renderer.close() } catch (_: Exception) {}
        }
    }

    fun printBitmap(context: Context, macAddress: String, source: Bitmap) {
        runWithConnection(context, macAddress) { out ->
            writeBitmapToStream(out, source)
            out.write(byteArrayOf(0x1B, 0x64, 0x05))
        }
    }

    private fun writeBitmapToStream(out: OutputStream, source: Bitmap) {
        val cropped = cropWhiteMargins(source)
        val targetHeight = ((cropped.height.toFloat() / cropped.width.toFloat()) * PRINTER_WIDTH_DOTS)
            .toInt()
            .coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(cropped, PRINTER_WIDTH_DOTS, targetHeight, true)
        if (cropped !== source) cropped.recycle()

        try {
            val widthBytes = PRINTER_WIDTH_DOTS / 8
            var yStart = 0
            while (yStart < scaled.height) {
                val sliceH = minOf(SLICE_HEIGHT, scaled.height - yStart)
                val baos = ByteArrayOutputStream()

                baos.write(0x1D)
                baos.write(0x76)
                baos.write(0x30)
                baos.write(0x00)
                baos.write(widthBytes and 0xFF)
                baos.write((widthBytes shr 8) and 0xFF)
                baos.write(sliceH and 0xFF)
                baos.write((sliceH shr 8) and 0xFF)

                val rowPixels = IntArray(PRINTER_WIDTH_DOTS)
                for (y in yStart until (yStart + sliceH)) {
                    scaled.getPixels(rowPixels, 0, PRINTER_WIDTH_DOTS, 0, y, PRINTER_WIDTH_DOTS, 1)
                    for (byteIdx in 0 until widthBytes) {
                        var b = 0
                        for (bit in 0 until 8) {
                            val px = rowPixels[byteIdx * 8 + bit]
                            val r = (px shr 16) and 0xFF
                            val g = (px shr 8) and 0xFF
                            val bl = px and 0xFF
                            val luma = (0.299 * r + 0.587 * g + 0.114 * bl).toInt()
                            if (luma < 175) {
                                b = b or (1 shl (7 - bit))
                            }
                        }
                        baos.write(b)
                    }
                }

                writeChunked(out, baos.toByteArray())
                Thread.sleep(60)
                yStart += sliceH
            }
        } finally {
            scaled.recycle()
        }
    }

    private fun cropWhiteMargins(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        var minX = w
        var minY = h
        var maxX = 0
        var maxY = 0
        var foundDark = false

        var y = 0
        while (y < h) {
            val rowOffset = y * w
            var x = 0
            while (x < w) {
                val px = pixels[rowOffset + x]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                if (r < 240 || g < 240 || b < 240) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                    foundDark = true
                }
                x += 2
            }
            y += 2
        }

        if (!foundDark || maxX <= minX || maxY <= minY) return src

        val pad = 8
        val left = (minX - pad).coerceAtLeast(0)
        val top = (minY - pad).coerceAtLeast(0)
        val right = (maxX + pad).coerceAtMost(w - 1)
        val bottom = (maxY + pad).coerceAtMost(h - 1)

        return Bitmap.createBitmap(src, left, top, right - left + 1, bottom - top + 1)
    }
}
