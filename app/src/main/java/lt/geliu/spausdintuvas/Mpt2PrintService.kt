package lt.geliu.spausdintuvas

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
// 1. PAGRINDINIS EKRANAS (PRINTERIO PASIRINKIMAS IR DALINIMOSI PRIĖMIMAS)
// ============================================================================
class MainActivity : Activity() {

    private val PREFS_NAME = "mpt2_clean_printer_prefs"
    private val KEY_PRINTER_MAC = "printer_mac"
    private val KEY_PRINTER_NAME = "printer_name"
    private val REQ_BT_PERMS = 101

    private lateinit var statusText: TextView
    private lateinit var deviceListView: ListView
    private val pairedDevices = mutableListOf<BluetoothDevice>()
    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        ensureBluetoothPermissions()

        // Jei į programėlę pasidalinta PDF arba nuotrauka iš „Gėlių Apskaitos“
        if (intent?.action == Intent.ACTION_SEND) {
            handleIncomingShare(intent)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.action == Intent.ACTION_SEND) {
            handleIncomingShare(intent)
        }
    }

    /**
     * Sukuria paprastą, švarią vartotojo sąsają be papildomų XML failų.
     */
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
            setPadding(0, 0, 0, 24)
        }
        root.addView(statusText)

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

    private fun ensureBluetoothPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val needed = arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
            val missing = needed.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing) {
                requestPermissions(needed, REQ_BT_PERMS)
                return
            }
        }
        loadPairedDevices()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BT_PERMS) {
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
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_PRINTER_MAC, device.address)
            .putString(KEY_PRINTER_NAME, device.name ?: device.address)
            .apply()
        updateStatusLabel()
        toast("Pasirinktas: ${device.name ?: device.address}")
    }

    private fun getSavedMac(): String? {
        return getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PRINTER_MAC, null)
    }

    private fun updateStatusLabel() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val name = prefs.getString(KEY_PRINTER_NAME, null)
        val mac = prefs.getString(KEY_PRINTER_MAC, null)
        statusText.text = if (mac != null) {
            "Pasirinktas spausdintuvas: $name ($mac)\nNorėdami spausdinti iš naršyklės, įjunkite „MPT-II Spausdintuvas“ spausdinimo nustatymuose."
        } else {
            "Spausdintuvas nepasirinktas. Pasirinkite MPT-II iš sąrašo apačioje."
        }
    }

    private fun runTestPrint() {
        val mac = getSavedMac()
        if (mac == null) {
            toast("Pirmiausia pasirinkite MPT-II spausdintuvą!")
            return
        }
        toast("Spausdinamas testas...")
        executor.execute {
            try {
                EscPosBluetoothPrinter.printTest(this, mac)
                runOnUiThread { toast("Testas atspausdintas!") }
            } catch (e: Exception) {
                runOnUiThread { toast("Klaida: ${e.message}") }
            }
        }
    }

    /**
     * Priima PDF arba nuotrauką per „Dalintis“ mygtuką ir iš karto atspausdina.
     */
    private fun handleIncomingShare(shareIntent: Intent) {
        val mac = getSavedMac()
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
// 2. ANDROID SISTEMOS SPAUSDINIMO TARNYBA (KAIP RAWBT, TIK VISIŠKAI ŠVARI)
// ============================================================================
class Mpt2PrintService : PrintService() {

    private val PREFS_NAME = "mpt2_clean_printer_prefs"
    private val KEY_PRINTER_MAC = "printer_mac"
    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession {
        return object : PrinterDiscoverySession() {
            override fun onStartPrinterDiscovery(priorityList: MutableList<PrinterId>) {
                val printerId = generatePrinterId("mpt2_58mm_clean")
                val thermal58 = PrintAttributes.MediaSize(
                    "THERMAL_58MM",
                    "58 mm čekis",
                    2283, // ~58 mm tūkstantosiomis colio dalimis
                    11811 // ~300 mm ilgio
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
        val mac = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PRINTER_MAC, null)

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

        // Nukopijuojame PDF į laikiną failą, kad galėtume saugiai spausdinti foninėje gijoje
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
                printJob.complete()
            } catch (e: Exception) {
                printJob.fail("Spausdinimo klaida: ${e.message}")
            } finally {
                tempFile.delete()
            }
        }
    }
}

// ============================================================================
// 3. ESC/POS BLUETOOTH SPAUSDINIMO VARIKLIS (MPT-II 58 mm = 384 TAŠKAI)
// ============================================================================
object EscPosBluetoothPrinter {

    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private const val PRINTER_WIDTH_DOTS = 384 // Tikslus MPT-II 58 mm galvutės plotis
    private const val SLICE_HEIGHT = 200       // Saugus juostos aukštis Bluetooth buferiui

    @SuppressLint("MissingPermission")
    private fun openSocket(context: Context, macAddress: String): BluetoothSocket {
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = btManager.adapter ?: throw IllegalStateException("Bluetooth nepasiekiamas.")
        if (!adapter.isEnabled) throw IllegalStateException("Bluetooth išjungtas.")

        val device = adapter.getRemoteDevice(macAddress)
        adapter.cancelDiscovery()

        val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
        socket.connect()
        return socket
    }

    /**
     * Paprastas bandomasis spausdinimas ryšiui patikrinti.
     */
    fun printTest(context: Context, macAddress: String) {
        val socket = openSocket(context, macAddress)
        try {
            val out = socket.outputStream
            out.write(byteArrayOf(0x1B, 0x40)) // ESC @ (Inicializacija)
            out.write("MPT-II 58mm RYŠYS VEIKIA!\n".toByteArray(Charsets.UTF_8))
            out.write("Be jokiu reklamu ir uzrasu.\n\n\n".toByteArray(Charsets.UTF_8))
            out.flush()
            Thread.sleep(250)
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    /**
     * Atspausdina visus PDF puslapius, automatiškai apkarpydamas tuščius baltus kraštus.
     */
    fun printPdfDescriptor(context: Context, macAddress: String, pfd: ParcelFileDescriptor) {
        val renderer = PdfRenderer(pfd)
        val socket = openSocket(context, macAddress)
        try {
            val out = socket.outputStream
            out.write(byteArrayOf(0x1B, 0x40)) // ESC @

            for (i in 0 until renderer.pageCount) {
                val page = renderer.openPage(i)
                try {
                    // Renderiname aukšta raiška (x3), kad smulkus tekstas būtų itin ryškus
                    val scale = 3
                    val rawBmp = Bitmap.createBitmap(
                        page.width * scale,
                        page.height * scale,
                        Bitmap.Config.ARGB_8888
                    )
                    val canvas = Canvas(rawBmp)
                    canvas.drawColor(Color.WHITE)
                    page.render(rawBmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)

                    writeBitmapToStream(out, rawBmp)
                    rawBmp.recycle()
                } finally {
                    page.close()
                }
            }

            // Pastumiame popierių 3 eilutėmis į priekį, kad būtų patogu nuplėšti (jokių reklamų!)
            out.write(byteArrayOf(0x1B, 0x64, 0x03))
            out.flush()
            Thread.sleep(300)
        } finally {
            try { renderer.close() } catch (_: Exception) {}
            try { socket.close() } catch (_: Exception) {}
        }
    }

    /**
     * Atspausdina vieną nuotrauką (Bitmap).
     */
    fun printBitmap(context: Context, macAddress: String, source: Bitmap) {
        val socket = openSocket(context, macAddress)
        try {
            val out = socket.outputStream
            out.write(byteArrayOf(0x1B, 0x40)) // ESC @
            writeBitmapToStream(out, source)
            out.write(byteArrayOf(0x1B, 0x64, 0x03)) // Pastumti 3 eilutes
            out.flush()
            Thread.sleep(300)
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    /**
     * Apkarpo baltus kraštus, pritaiko tiksliai 384 taškų pločiui ir išsiunčia ESC/POS GS v 0 komandomis.
     */
    private fun writeBitmapToStream(out: OutputStream, source: Bitmap) {
        val cropped = cropWhiteMargins(source)
        val targetHeight = ((cropped.height.toFloat() / cropped.width.toFloat()) * PRINTER_WIDTH_DOTS)
            .toInt()
            .coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(cropped, PRINTER_WIDTH_DOTS, targetHeight, true)
        if (cropped !== source) cropped.recycle()

        try {
            val widthBytes = PRINTER_WIDTH_DOTS / 8 // 48 baitai eilutėje
            var yStart = 0
            while (yStart < scaled.height) {
                val sliceH = minOf(SLICE_HEIGHT, scaled.height - yStart)
                val baos = ByteArrayOutputStream()

                // ESC/POS komanda: GS v 0 m xL xH yL yH [duomenys]
                baos.write(0x1D)
                baos.write(0x76)
                baos.write(0x30)
                baos.write(0x00) // Normalus dydis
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
                            // Tamsus pikselis (< 175) = spausdinamas juodas taškas
                            if (luma < 175) {
                                b = b or (1 shl (7 - bit))
                            }
                        }
                        baos.write(b)
                    }
                }

                out.write(baos.toByteArray())
                out.flush()
                // Trumpa pauzė, kad MPT-II Bluetooth buferis spėtų apdoroti juostą
                Thread.sleep(60)
                yStart += sliceH
            }
        } finally {
            scaled.recycle()
        }
    }

    /**
     * Automatiškai nukerpa baltus A4 lapo kraštus aplink čekio tekstą,
     * kad čekis užimtų visą 58 mm popieriaus plotį ir nebūtų sumažintas.
     */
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

        // Tikriname kas antrą pikselį dėl greičio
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
