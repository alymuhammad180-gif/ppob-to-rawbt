package com.example.ppobtorawbt

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var etPreview: EditText
    private lateinit var btnPilihGambar: Button
    private lateinit var btnCetak: Button

    // Lebar standar printer thermal 58mm
    private val maxCharsPerLine = 32

    // Biaya admin toko otomatis (ubah angkanya sesuai keinginan)
    private val biayaAdmin = 2000L

    // Penyimpanan alamat printer Bluetooth yang dipilih
    private val prefsName = "bt_printer_prefs"
    private val keyPrinterAddress = "printer_address"
    private val keyPrinterName = "printer_name"

    // UUID standar Serial Port Profile (SPP) untuk printer thermal Bluetooth
    private val sppUuid: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    private var pendingBytesToPrint: ByteArray? = null
    private var openPickerAfterPermission = false

    private val pickFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { prosesFileOcr(it) }
    }

    private val requestBluetoothPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val granted = permissions.values.all { it }
        if (granted) {
            if (openPickerAfterPermission) {
                openPickerAfterPermission = false
                tampilkanPilihanPrinter()
            } else {
                pendingBytesToPrint?.let { bytes ->
                    pendingBytesToPrint = null
                    cetakKePrinterTersimpan(bytes)
                }
            }
        } else {
            Toast.makeText(this, "Izin Bluetooth diperlukan untuk mencetak", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_main)

            etPreview = findViewById(R.id.etPreview)
            btnPilihGambar = findViewById(R.id.btnPilihGambar)
            btnCetak = findViewById(R.id.btnCetak)

            btnPilihGambar.setOnClickListener {
                pickFileLauncher.launch(arrayOf("image/*", "application/pdf"))
            }

            // Tekan biasa = langsung cetak ke printer Bluetooth tersimpan
            btnCetak.setOnClickListener {
                val teksSiapCetak = etPreview.text.toString()
                if (teksSiapCetak.isBlank()) {
                    Toast.makeText(this, "Tidak ada teks untuk dicetak", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val bytes = susunByteEscPos(teksSiapCetak)
                mulaiProsesCetakBluetooth(bytes)
            }

            // Tekan tahan tombol Cetak = ganti printer Bluetooth
            btnCetak.setOnLongClickListener {
                if (cekDanMintaIzinBluetooth(forPicker = true)) {
                    tampilkanPilihanPrinter()
                }
                true
            }

            handleShareIntent(intent)
        } catch (e: Throwable) {
            val tv = android.widget.TextView(this).apply {
                text = "ERROR:\n\n${e.stackTraceToString()}"
                setPadding(32, 64, 32, 32)
                setTextIsSelectable(true)
            }
            setContentView(android.widget.ScrollView(this).apply { addView(tv) })
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) {
            val mime = intent.type.orEmpty()
            if (mime.startsWith("image/") || mime.equals("application/pdf", ignoreCase = true)) {
                val fileUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }

                if (fileUri != null) {
                    prosesFileOcr(fileUri, mime)
                } else {
                    Toast.makeText(this, "Gagal mengambil file", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun prosesFileOcr(fileUri: Uri, mimeOverride: String? = null) {
        val mime = mimeOverride ?: contentResolver.getType(fileUri).orEmpty()
        val isPdf = mime.equals("application/pdf", ignoreCase = true) ||
            fileUri.toString().endsWith(".pdf", ignoreCase = true)

        if (isPdf) {
            prosesPdfOcr(fileUri)
        } else {
            prosesGambarOcr(fileUri)
        }
    }

    private fun prosesPdfOcr(pdfUri: Uri) {
        etPreview.setText("Sedang membaca PDF...")
        Thread {
            var pfd: android.os.ParcelFileDescriptor? = null
            var renderer: PdfRenderer? = null
            val bitmaps = mutableListOf<Bitmap>()
            try {
                pfd = contentResolver.openFileDescriptor(pdfUri, "r")
                    ?: throw IllegalStateException("File PDF tidak bisa dibuka")
                renderer = PdfRenderer(pfd)

                val pageCount = renderer.pageCount
                if (pageCount <= 0) {
                    throw IllegalStateException("PDF kosong")
                }

                val maxPages = minOf(pageCount, 3)
                for (i in 0 until maxPages) {
                    val page = renderer.openPage(i)
                    val scale = 2.0f
                    val width = (page.width * scale).toInt().coerceAtLeast(1)
                    val height = (page.height * scale).toInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    page.close()
                    bitmaps.add(bitmap)
                }

                val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                val combinedLines = mutableListOf<Text.Line>()
                var yOffset = 0

                fun processPage(index: Int) {
                    if (index >= bitmaps.size) {
                        runOnUiThread {
                            if (combinedLines.isEmpty()) {
                                etPreview.setText("")
                                Toast.makeText(this, "Teks PDF tidak terbaca", Toast.LENGTH_LONG).show()
                            } else {
                                val hasilRapi = formatStrukFromLines(combinedLines)
                                etPreview.setText(hasilRapi)
                            }
                        }
                        return
                    }

                    val bmp = bitmaps[index]
                    val inputImage = InputImage.fromBitmap(bmp, 0)
                    recognizer.process(inputImage)
                        .addOnSuccessListener { visionText ->
                            for (block in visionText.textBlocks) {
                                for (line in block.lines) {
                                    line.boundingBox?.let { box ->
                                        box.offset(0, yOffset)
                                    }
                                    combinedLines.add(line)
                                }
                            }
                            yOffset += bmp.height + 40
                            processPage(index + 1)
                        }
                        .addOnFailureListener { e ->
                            runOnUiThread {
                                etPreview.setText("")
                                Toast.makeText(this, "OCR PDF Gagal: ${e.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                }

                runOnUiThread { processPage(0) }
            } catch (e: Exception) {
                runOnUiThread {
                    etPreview.setText("")
                    Toast.makeText(this, "Error baca PDF: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                try {
                    renderer?.close()
                } catch (_: Exception) {
                }
                try {
                    pfd?.close()
                } catch (_: Exception) {
                }
            }
        }.start()
    }

    // ==================== CETAK LANGSUNG BLUETOOTH (TANPA RAWBT) ====================
    private fun cekDanMintaIzinBluetooth(forPicker: Boolean = false): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val connectGranted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
            val scanGranted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED

            if (!connectGranted || !scanGranted) {
                openPickerAfterPermission = forPicker
                requestBluetoothPermission.launch(
                    arrayOf(
                        Manifest.permission.BLUETOOTH_CONNECT,
                        Manifest.permission.BLUETOOTH_SCAN
                    )
                )
                return false
            }
        }
        return true
    }

    private fun getBluetoothAdapter(): BluetoothAdapter? {
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter
    }

    private fun mulaiProsesCetakBluetooth(bytes: ByteArray) {
        if (!cekDanMintaIzinBluetooth(forPicker = false)) {
            pendingBytesToPrint = bytes
            return
        }
        cetakKePrinterTersimpan(bytes)
    }

    private fun cetakKePrinterTersimpan(bytes: ByteArray) {
        val prefs = getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val savedAddress = prefs.getString(keyPrinterAddress, null)

        if (savedAddress.isNullOrBlank()) {
            pendingBytesToPrint = bytes
            tampilkanPilihanPrinter()
            return
        }

        val adapter = getBluetoothAdapter()
        if (adapter == null || !adapter.isEnabled) {
            Toast.makeText(this, "Nyalakan Bluetooth di HP terlebih dahulu", Toast.LENGTH_LONG).show()
            return
        }

        kirimBytesViaSocket(adapter, savedAddress, bytes)
    }

    @SuppressLint("MissingPermission")
    private fun tampilkanPilihanPrinter() {
        val adapter = getBluetoothAdapter()
        if (adapter == null) {
            Toast.makeText(this, "HP tidak mendukung Bluetooth", Toast.LENGTH_LONG).show()
            return
        }
        if (!adapter.isEnabled) {
            Toast.makeText(this, "Nyalakan Bluetooth di HP terlebih dahulu", Toast.LENGTH_LONG).show()
            return
        }

        val pairedDevices: List<BluetoothDevice> = adapter.bondedDevices?.toList().orEmpty()
        if (pairedDevices.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Belum Ada Printer")
                .setMessage("Silakan hubungkan (pair) printer Bluetooth 58mm Anda dulu di Pengaturan Bluetooth HP.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val namaPerangkat = pairedDevices.map { "${it.name ?: "Printer"} (${it.address})" }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Pilih Printer Bluetooth")
            .setItems(namaPerangkat) { _, which ->
                val device = pairedDevices[which]
                getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
                    .putString(keyPrinterAddress, device.address)
                    .putString(keyPrinterName, device.name ?: "Printer")
                    .apply()

                Toast.makeText(this, "Printer disimpan: ${device.name}", Toast.LENGTH_SHORT).show()

                pendingBytesToPrint?.let { bytes ->
                    pendingBytesToPrint = null
                    kirimBytesViaSocket(adapter, device.address, bytes)
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun kirimBytesViaSocket(adapter: BluetoothAdapter, address: String, bytes: ByteArray) {
        Toast.makeText(this, "Mencetak...", Toast.LENGTH_SHORT).show()

        Thread {
            var socket: BluetoothSocket? = null
            try {
                val device = adapter.getRemoteDevice(address)
                socket = device.createRfcommSocketToServiceRecord(sppUuid)
                adapter.cancelDiscovery()
                socket.connect()

                val outputStream = socket.outputStream
                outputStream.write(bytes)
                outputStream.flush()
                Thread.sleep(300)

                runOnUiThread {
                    Toast.makeText(this, "Berhasil dicetak", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Gagal cetak: ${e.message}. Pastikan printer menyala.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }
        }.start()
    }

    // ==================== OCR & FORMAT STRUK ====================
    private fun prosesGambarOcr(imageUri: Uri) {
        try {
            etPreview.setText("Sedang membaca struk...")
            val image = InputImage.fromFilePath(this, imageUri)
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    val hasilRapi = formatStrukOtomatis(visionText)
                    etPreview.setText(hasilRapi)
                }
                .addOnFailureListener { e ->
                    etPreview.setText("")
                    Toast.makeText(this, "OCR Gagal: ${e.message}", Toast.LENGTH_LONG).show()
                }
        } catch (e: Exception) {
            etPreview.setText("")
            Toast.makeText(this, "Error baca file: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun formatStrukOtomatis(visionText: Text): String {
        val allLines = mutableListOf<Text.Line>()
        for (block in visionText.textBlocks) {
            allLines.addAll(block.lines)
        }
        return formatStrukFromLines(allLines)
    }

    private fun formatStrukFromLines(lines: List<Text.Line>): String {
        val allLines = lines.sortedBy { it.boundingBox?.centerY() ?: 0 }
        val rawFullText = allLines.joinToString(" ") { it.text }.uppercase()

        val isTokenPln = rawFullText.contains("STROOM") ||
            rawFullText.contains("LISTRIK PRABAYAR") ||
            rawFullText.contains("NO METER") ||
            rawFullText.contains("IDPEL") ||
            rawFullText.contains("TARIF/DAYA")

        val isTagihan = rawFullText.contains("TAGIHAN") ||
            rawFullText.contains("NO.PELANGGAN") ||
            rawFullText.contains("NO PELANGGAN") ||
            rawFullText.contains("PERIODE TAGIHAN") ||
            rawFullText.contains("JUMLAH TAGIHAN") ||
            rawFullText.contains("TELKOM") ||
            rawFullText.contains("INDIHOME") ||
            rawFullText.contains("PDAM") ||
            rawFullText.contains("BPJS")

        return when {
            isTokenPln -> formatStrukTokenPln(allLines)
            isTagihan -> formatStrukTagihan(allLines)
            else -> formatStrukEwallet(allLines)
        }
    }

    // ==================== FORMAT KHUSUS TAGIHAN (TELKOM, PDAM, BPJS, DLL) ====================
    private fun formatStrukTagihan(allLines: List<Text.Line>): String {
        var startY = Int.MIN_VALUE
        for (line in allLines) {
            val t = line.text.trim()
            if (t.contains("Struk Pembayaran", ignoreCase = true) ||
                t.contains("No. Pesanan", ignoreCase = true) ||
                t.contains("Produk", ignoreCase = true)
            ) {
                startY = (line.boundingBox?.top ?: 0) - 20
                break
            }
        }

        var endY = Int.MAX_VALUE
        for (line in allLines) {
            val t = line.text.trim()
            if (t.contains("Biaya-biaya yang ditagihkan", ignoreCase = true) ||
                t.contains("Nota ini sah", ignoreCase = true) ||
                t.contains("PT Shopee", ignoreCase = true) ||
                t.contains("NPWP", ignoreCase = true)
            ) {
                endY = (line.boundingBox?.top ?: Int.MAX_VALUE) - 10
                break
            }
        }

        val filteredLines = allLines.filter { line ->
            val y = line.boundingBox?.centerY() ?: 0
            y in startY..endY && line.text.trim().isNotBlank()
        }

        val groupedRows = groupLinesByY(filteredLines)

        var judulTagihan = "STRUK TAGIHAN"
        var noPesanan = ""
        var produk = ""
        var noPelanggan = ""
        var nama = ""
        var periode = ""
        var tanggal = ""
        var jumlahTagihan = 0L

        for (row in groupedRows) {
            row.sortBy { it.boundingBox?.left ?: 0 }
            val parts = row.map { it.text.trim().removePrefix("|").trim() }.filter { it.isNotBlank() }
            if (parts.isEmpty()) continue
            val gabung = parts.joinToString(" ")

            when {
                gabung.contains("Struk Pembayaran", ignoreCase = true) -> {
                    judulTagihan = gabung.uppercase()
                }
                gabung.contains("No. Pesanan", ignoreCase = true) -> {
                    noPesanan = gabung.substringAfter(":").trim()
                }
                gabung.startsWith("Produk", ignoreCase = true) -> {
                    produk = if (parts.size >= 2) parts.drop(1).joinToString(" ") else gabung.removePrefix("Produk").trim()
                }
                gabung.contains("Pelanggan", ignoreCase = true) -> {
                    noPelanggan = if (parts.size >= 2) {
                        parts.drop(1).joinToString(" ")
                    } else {
                        gabung.replace(Regex("No\\.?\\s*Pelanggan", RegexOption.IGNORE_CASE), "").trim()
                    }
                }
                gabung.startsWith("Nama", ignoreCase = true) && !gabung.contains("International", true) -> {
                    nama = if (parts.size >= 2) parts.drop(1).joinToString(" ") else gabung.removePrefix("Nama").trim()
                }
                gabung.contains("Periode Tagihan", ignoreCase = true) -> {
                    periode = if (parts.size >= 2) parts.drop(1).joinToString(" ") else gabung.replace("Periode Tagihan", "", true).trim()
                }
                gabung.contains("Tanggal Transaksi", ignoreCase = true) -> {
                    tanggal = if (parts.size >= 2) parts.drop(1).joinToString(" ") else gabung.replace("Tanggal Transaksi", "", true).trim()
                }
                gabung.contains("Jumlah Tagihan", ignoreCase = true) -> {
                    val angkaStr = if (parts.size >= 2) parts.drop(1).joinToString(" ") else gabung
                    jumlahTagihan = ambilAngka(angkaStr)
                }
            }
        }

        val sb = StringBuilder()
        sb.appendLine(centerText("KEDAI LAMPUNG"))
        sb.appendLine(centerText(wrapText(judulTagihan, maxCharsPerLine)))
        sb.appendLine("-".repeat(maxCharsPerLine))

        if (noPesanan.isNotEmpty()) {
            sb.appendLine("No. Pesanan:")
            sb.appendLine(wrapText(noPesanan, maxCharsPerLine))
        }
        if (tanggal.isNotEmpty()) sb.appendLine(formatLeftRight("Tanggal", tanggal, maxCharsPerLine))
        sb.appendLine("-".repeat(maxCharsPerLine))

        if (produk.isNotEmpty()) sb.appendLine(formatLeftRight("Produk", produk, maxCharsPerLine))
        if (noPelanggan.isNotEmpty()) sb.appendLine(formatLeftRight("No. Pelanggan", noPelanggan, maxCharsPerLine))
        if (nama.isNotEmpty()) sb.appendLine(formatLeftRight("Nama", nama, maxCharsPerLine))
        if (periode.isNotEmpty()) sb.appendLine(formatLeftRight("Periode", periode, maxCharsPerLine))

        sb.appendLine()

        if (jumlahTagihan > 0L) {
            val totalBayar = jumlahTagihan + biayaAdmin
            sb.appendLine(formatLeftRight("Tagihan", formatRupiah(jumlahTagihan), maxCharsPerLine))
            sb.appendLine(formatLeftRight("Biaya Admin", formatRupiah(biayaAdmin), maxCharsPerLine))
            sb.appendLine(formatLeftRight("Total Bayar", formatRupiah(totalBayar), maxCharsPerLine))
        }

        sb.appendLine("-".repeat(maxCharsPerLine))
        sb.appendLine(centerText("TERIMA KASIH"))
        return sb.toString()
    }

    // ==================== FORMAT KHUSUS TOKEN PLN ====================
    private fun formatStrukTokenPln(allLines: List<Text.Line>): String {
        var startY = Int.MIN_VALUE
        for (line in allLines) {
            val t = line.text.trim()
            if (t.contains("No. Pesanan", ignoreCase = true) ||
                t.contains("TANGGAL TRANSAKSI", ignoreCase = true) ||
                t.contains("LISTRIK PRABAYAR", ignoreCase = true)
            ) {
                startY = (line.boundingBox?.top ?: 0) - 20
                break
            }
        }

        var endY = Int.MAX_VALUE
        for (line in allLines) {
            val t = line.text.trim()
            if (t.contains("Informasi Hubungi", ignoreCase = true) ||
                t.contains("Call Center", ignoreCase = true) ||
                t.contains("Download PLN", ignoreCase = true) ||
                t.contains("Biaya-biaya yang ditagihkan", ignoreCase = true) ||
                t.contains("Nota ini sah", ignoreCase = true) ||
                t.contains("PT Shopee", ignoreCase = true) ||
                t.contains("BANK BTN", ignoreCase = true)
            ) {
                endY = (line.boundingBox?.top ?: Int.MAX_VALUE) - 10
                break
            }
        }

        val filteredLines = allLines.filter { line ->
            val y = line.boundingBox?.centerY() ?: 0
            y in startY..endY && line.text.trim().isNotBlank()
        }

        val groupedRows = groupLinesByY(filteredLines)

        var noPesanan = ""
        var tanggal = ""
        var noMeter = ""
        var idpel = ""
        var nama = ""
        var tarifDaya = ""
        var rpBayar = ""
        var rpStroom = ""
        var jmlKwh = ""
        var stroomToken = ""

        for (row in groupedRows) {
            row.sortBy { it.boundingBox?.left ?: 0 }
            val parts = row.map { it.text.trim() }.filter { it.isNotBlank() }
            if (parts.isEmpty()) continue
            val gabung = parts.joinToString(" ")
            val value = if (parts.size >= 2) parts.drop(1).joinToString(" ") else ""

            when {
                gabung.contains("No. Pesanan", ignoreCase = true) -> {
                    noPesanan = gabung.substringAfter(":").trim()
                }
                gabung.contains("TANGGAL TRANSAKSI", ignoreCase = true) -> {
                    tanggal = if (value.isNotEmpty()) value else gabung.replace("TANGGAL TRANSAKSI", "", ignoreCase = true).trim()
                }
                gabung.contains("NO METER", ignoreCase = true) -> {
                    noMeter = if (value.isNotEmpty()) value else gabung.replace("NO METER", "", ignoreCase = true).trim()
                }
                gabung.startsWith("IDPEL", ignoreCase = true) -> {
                    idpel = if (value.isNotEmpty()) value else gabung.replace("IDPEL", "", ignoreCase = true).trim()
                }
                gabung.startsWith("NAMA", ignoreCase = true) -> {
                    nama = if (value.isNotEmpty()) value else gabung.replace("NAMA", "", ignoreCase = true).trim()
                }
                gabung.contains("TARIF/DAYA", ignoreCase = true) -> {
                    tarifDaya = if (value.isNotEmpty()) value else gabung.replace("TARIF/DAYA", "", ignoreCase = true).trim()
                }
                gabung.contains("RP BAYAR", ignoreCase = true) -> {
                    rpBayar = if (value.isNotEmpty()) value else gabung.replace("RP BAYAR", "", ignoreCase = true).trim()
                }
                gabung.contains("RP STROOM", ignoreCase = true) -> {
                    rpStroom = if (value.isNotEmpty()) value else gabung.replace(Regex("RP\\s*STROOM/?TOKEN", RegexOption.IGNORE_CASE), "").trim()
                }
                gabung.contains("JML KWH", ignoreCase = true) -> {
                    jmlKwh = if (value.isNotEmpty()) value else gabung.replace("JML KWH", "", ignoreCase = true).trim()
                }
                gabung.contains("STROOM/TOKEN", ignoreCase = true) || gabung.startsWith("STROOM", ignoreCase = true) -> {
                    stroomToken = if (value.isNotEmpty()) value else gabung.replace(Regex("STROOM/?TOKEN", RegexOption.IGNORE_CASE), "").trim()
                }
            }
        }

        val sb = StringBuilder()
        sb.appendLine(centerText("KEDAI LAMPUNG"))
        sb.appendLine(centerText("STRUK TOKEN PLN"))
        sb.appendLine("-".repeat(maxCharsPerLine))

        if (noPesanan.isNotEmpty()) {
            sb.appendLine("No. Pesanan:")
            sb.appendLine(wrapText(noPesanan, maxCharsPerLine))
        }
        if (tanggal.isNotEmpty()) {
            sb.appendLine(formatLeftRight("Tanggal", tanggal, maxCharsPerLine))
        }
        sb.appendLine("-".repeat(maxCharsPerLine))

        if (noMeter.isNotEmpty()) sb.appendLine(formatLeftRight("NO METER", noMeter, maxCharsPerLine))
        if (idpel.isNotEmpty()) sb.appendLine(formatLeftRight("IDPEL", idpel, maxCharsPerLine))
        if (nama.isNotEmpty()) {
            if (nama.length + 5 <= maxCharsPerLine) {
                sb.appendLine(formatLeftRight("NAMA", nama, maxCharsPerLine))
            } else {
                sb.appendLine("NAMA:")
                sb.appendLine(wrapText(nama, maxCharsPerLine))
            }
        }
        if (tarifDaya.isNotEmpty()) sb.appendLine(formatLeftRight("TARIF/DAYA", tarifDaya, maxCharsPerLine))
        if (jmlKwh.isNotEmpty()) sb.appendLine(formatLeftRight("JML KWH", jmlKwh, maxCharsPerLine))
        if (rpStroom.isNotEmpty()) sb.appendLine(formatLeftRight("RP STROOM/TOKEN", rpStroom, maxCharsPerLine))

        if (stroomToken.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("STROOM/TOKEN:")
            sb.appendLine("<<BESAR>>$stroomToken<</BESAR>>")
            sb.appendLine()
        }

        if (rpBayar.isNotEmpty()) {
            val nominalAsli = ambilAngka(rpBayar)
            if (nominalAsli > 0L) {
                val totalBayar = nominalAsli + biayaAdmin
                sb.appendLine(formatLeftRight("RP BAYAR", formatRupiah(nominalAsli), maxCharsPerLine))
                sb.appendLine(formatLeftRight("Biaya Admin", formatRupiah(biayaAdmin), maxCharsPerLine))
                sb.appendLine(formatLeftRight("Total Bayar", formatRupiah(totalBayar), maxCharsPerLine))
            } else {
                sb.appendLine(formatLeftRight("RP BAYAR", rpBayar, maxCharsPerLine))
            }
        }

        sb.appendLine("-".repeat(maxCharsPerLine))
        sb.appendLine(centerText("TERIMA KASIH"))
        return sb.toString()
    }

    // ==================== FORMAT KHUSUS E-WALLET (DANA, OVO, GOPAY, DLL) ====================
    private fun formatStrukEwallet(allLines: List<Text.Line>): String {
        var startY = Int.MIN_VALUE
        for (line in allLines) {
            val t = line.text.trim()
            if (t.contains("Berhasil", ignoreCase = true) ||
                t.contains("Waktu Selesai", ignoreCase = true) ||
                t.contains("Diterima oleh Penerima", ignoreCase = true) ||
                t.contains("Rincian Transfer", ignoreCase = true) ||
                t.contains("Gagal", ignoreCase = true) ||
                t.contains("Diproses", ignoreCase = true)
            ) {
                startY = (line.boundingBox?.top ?: 0) - 20
                break
            }
        }

        var endY = Int.MAX_VALUE
        for (line in allLines) {
            val t = line.text.trim()
            if (t.contains("Download Aplikasi", ignoreCase = true) ||
                t.contains("Pasti Gratis", ignoreCase = true) ||
                t.contains("Download on the", ignoreCase = true) ||
                t.contains("App Store", ignoreCase = true) ||
                t.contains("Google Play", ignoreCase = true) ||
                t.contains("telah berizin", ignoreCase = true) ||
                t.contains("PT Airpay", ignoreCase = true) ||
                t.contains("Rincian Promo", ignoreCase = true) ||
                t.contains("Dilindungi oleh", ignoreCase = true)
            ) {
                endY = (line.boundingBox?.top ?: Int.MAX_VALUE) - 10
                break
            }
        }

        val filteredLines = allLines.filter { line ->
            val y = line.boundingBox?.centerY() ?: 0
            val inBox = y in startY..endY
            val clean = bersihkanWatermark(line.text)
            inBox && clean.isNotBlank() && !isWatermarkMurni(clean)
        }

        val fullTextUpper = filteredLines.joinToString(" ") { it.text }.uppercase()
        val judulStruk = when {
            fullTextUpper.contains("GOPAY") || fullTextUpper.contains("GO-PAY") -> "STRUK TOP UP GOPAY"
            fullTextUpper.contains("DANA") -> "STRUK TOP UP DANA"
            fullTextUpper.contains("OVO") -> "STRUK TOP UP OVO"
            fullTextUpper.contains("SHOPEEPAY") -> "STRUK TOP UP SHOPEEPAY"
            fullTextUpper.contains("LINKAJA") -> "STRUK TOP UP LINKAJA"
            fullTextUpper.contains("PDAM") -> "STRUK BAYAR PDAM"
            fullTextUpper.contains("BPJS") -> "STRUK BAYAR BPJS"
            fullTextUpper.contains("PULSA") -> "STRUK ISI PULSA"
            fullTextUpper.contains("TRANSFER") || fullTextUpper.contains("KIRIM KE") -> "STRUK TRANSFER"
            else -> "STRUK PEMBAYARAN PPOB"
        }

        // Gunakan toleransi vertikal lebih ketat agar baris terpotong seperti GOPAY TOPU-F... / KXXXXXXX tidak tergabung/tertimpa
        val groupedRows = groupLinesByY(filteredLines, factor = 0.45)

        var status = ""
        var waktu = ""
        val kirimKeLines = mutableListOf<String>()
        var tujuanAkun = ""
        val orderSnLines = mutableListOf<String>()
        var metodeBayar = ""
        var nominalAsli = 0L

        var skipNextRp = false
        var sedangBacaOrderSn = false
        var sedangBacaKirimKe = false
        var kirimKeY = 0
        var orderSnY = 0

        for (row in groupedRows) {
            row.sortBy { it.boundingBox?.left ?: 0 }
            val teksBaris = row.map { bersihkanWatermark(it.text) }.filter { it.isNotBlank() }
            if (teksBaris.isEmpty()) continue

            val gabung = teksBaris.joinToString(" ")
            val rowY = row.first().boundingBox?.centerY() ?: 0

            if (gabung.contains("Jumlah Kirim Uang", ignoreCase = true)) {
                skipNextRp = true
                sedangBacaOrderSn = false
                sedangBacaKirimKe = false
                continue
            }
            if (skipNextRp) {
                skipNextRp = false
                if (gabung.contains("Rp", ignoreCase = true)) continue
            }

            if (gabung.contains("Rincian Referensi", ignoreCase = true)) {
                sedangBacaOrderSn = false
                sedangBacaKirimKe = false
                continue
            }

            val isAkunLine = gabung.startsWith("DANA", ignoreCase = true) ||
                gabung.startsWith("OVO", ignoreCase = true) ||
                gabung.startsWith("GOPAY", ignoreCase = true) ||
                gabung.startsWith("GO-PAY", ignoreCase = true)

            if (sedangBacaKirimKe) {
                val isLabelBaru = gabung.startsWith("Waktu", ignoreCase = true) ||
                    gabung.startsWith("Metode", ignoreCase = true) ||
                    gabung.startsWith("Jumlah", ignoreCase = true) ||
                    gabung.startsWith("Order SN", ignoreCase = true) ||
                    gabung.startsWith("Rincian", ignoreCase = true) ||
                    gabung.startsWith("Lihat", ignoreCase = true) ||
                    isAkunLine ||
                    (rowY - kirimKeY) > 260
                if (isLabelBaru) {
                    sedangBacaKirimKe = false
                }
            }

            if (sedangBacaOrderSn) {
                val isEndSn = gabung.startsWith("Download", ignoreCase = true) ||
                    gabung.startsWith("Pasti Gratis", ignoreCase = true) ||
                    gabung.startsWith("Metode", ignoreCase = true) ||
                    gabung.startsWith("Jumlah", ignoreCase = true) ||
                    (rowY - orderSnY) > 160
                if (isEndSn) {
                    sedangBacaOrderSn = false
                } else {
                    orderSnLines.add(gabung)
                    continue
                }
            }

            when {
                gabung.equals("Berhasil", ignoreCase = true) ||
                    gabung.contains("Diterima oleh Penerima", ignoreCase = true) -> {
                    status = "Berhasil"
                }
                gabung.startsWith("Waktu Selesai", ignoreCase = true) -> {
                    waktu = if (gabung.contains(":")) {
                        gabung.substringAfter(":").trim()
                    } else {
                        teksBaris.drop(1).joinToString(" ").trim()
                    }
                }
                gabung.startsWith("Kirim Ke", ignoreCase = true) -> {
                    sedangBacaKirimKe = true
                    kirimKeY = rowY
                    val sisa = gabung.removePrefix("Kirim Ke").trim()
                    if (sisa.isNotEmpty()) {
                        if (sisa.startsWith("DANA", true) || sisa.startsWith("OVO", true) || sisa.startsWith("GOPAY", true)) {
                            tujuanAkun = sisa.replace(Regex(":\\s*"), ": ").trim()
                        } else {
                            kirimKeLines.add(sisa)
                        }
                    }
                }
                isAkunLine && gabung.contains(":") -> {
                    tujuanAkun = gabung.replace(Regex(":\\s*"), ": ").trim()
                }
                sedangBacaKirimKe -> {
                    kirimKeLines.add(gabung)
                }
                teksBaris.size >= 2 && teksBaris[0].contains("Metode Pembayaran", ignoreCase = true) -> {
                    metodeBayar = teksBaris.drop(1).joinToString(" ")
                }
                teksBaris.size >= 2 && teksBaris[0].contains("Jumlah Pembayaran", ignoreCase = true) -> {
                    nominalAsli = ambilAngka(teksBaris[1])
                }
                gabung.contains("Order SN", ignoreCase = true) -> {
                    sedangBacaOrderSn = true
                    orderSnY = rowY
                    if (teksBaris.size >= 2) {
                        orderSnLines.add(teksBaris.drop(1).joinToString(" "))
                    }
                }
            }
        }

        if (nominalAsli == 0L) {
            for (line in allLines) {
                val t = line.text.trim()
                if (t.matches(Regex("^Rp\\s*[0-9.]+$", RegexOption.IGNORE_CASE))) {
                    val nilai = ambilAngka(t)
                    if (nilai > 0L) {
                        nominalAsli = nilai
                        break
                    }
                }
            }
        }

        val sb = StringBuilder()
        sb.appendLine(centerText("KEDAI LAMPUNG"))
        sb.appendLine(centerText(judulStruk))
        sb.appendLine("-".repeat(maxCharsPerLine))

        if (status.isNotEmpty()) sb.appendLine(formatLeftRight("Status", status, maxCharsPerLine))
        if (waktu.isNotEmpty()) sb.appendLine(formatLeftRight("Waktu", waktu, maxCharsPerLine))
        sb.appendLine("-".repeat(maxCharsPerLine))

        if (kirimKeLines.isNotEmpty()) {
            sb.appendLine("Kirim Ke:")
            val gabunganNama = kirimKeLines.joinToString(" ").replace(Regex("\\s+"), " ").trim()
            sb.appendLine(wrapText(gabunganNama, maxCharsPerLine))
        }
        if (tujuanAkun.isNotEmpty()) {
            val label = if (tujuanAkun.contains(":")) {
                tujuanAkun.substringBefore(":").trim() + ":"
            } else {
                tujuanAkun.substringBefore(" ").trim() + ":"
            }
            val nomor = if (tujuanAkun.contains(":")) {
                tujuanAkun.substringAfter(":").trim()
            } else {
                tujuanAkun.substringAfter(" ").trim()
            }
            sb.appendLine(formatLeftRight(label, nomor, maxCharsPerLine))
        }
        if (orderSnLines.isNotEmpty()) {
            sb.appendLine("Order SN:")
            val gabunganSn = orderSnLines.joinToString("").replace(Regex("\\s+"), "").trim()
            sb.appendLine(wrapText(gabunganSn, maxCharsPerLine))
        }

        sb.appendLine()

        if (metodeBayar.isNotEmpty()) sb.appendLine(formatLeftRight("Metode Bayar", metodeBayar, maxCharsPerLine))
        if (nominalAsli > 0L) {
            val totalBayar = nominalAsli + biayaAdmin
            sb.appendLine(formatLeftRight("Jumlah Top Up", formatRupiah(nominalAsli), maxCharsPerLine))
            sb.appendLine(formatLeftRight("Biaya Admin", formatRupiah(biayaAdmin), maxCharsPerLine))
            sb.appendLine(formatLeftRight("Total Bayar", formatRupiah(totalBayar), maxCharsPerLine))
        }

        sb.appendLine("-".repeat(maxCharsPerLine))
        sb.appendLine(centerText("TERIMA KASIH"))
        return sb.toString()
    }

    private fun susunByteEscPos(teks: String): ByteArray {
        val out = ByteArrayOutputStream()

        // Reset printer ke mode normal (ESC @)
        out.write(byteArrayOf(0x1B, 0x40))

        // Perintah ESC/POS: Center + Tebal + Lebar 2x + Tinggi 2x (0x11)
        val besarOn = byteArrayOf(
            0x1B, 0x61, 0x01, // Center align
            0x1B, 0x45, 0x01, // Bold ON
            0x1D, 0x21, 0x11  // Double Width + Double Height
        )
        val besarOff = byteArrayOf(
            0x1D, 0x21, 0x00, // Ukuran Normal
            0x1B, 0x45, 0x00, // Bold OFF
            0x1B, 0x61, 0x00  // Left align kembali
        )

        for (baris in teks.trimEnd().split("\n")) {
            if (baris.contains("<<BESAR>>") && baris.contains("<</BESAR>>")) {
                val isiToken = baris
                    .replace("<<BESAR>>", "")
                    .replace("<</BESAR>>", "")
                    .trim()

                out.write(besarOn)
                val grup = isiToken.split(" ").filter { it.isNotBlank() }
                if (grup.size >= 4) {
                    val baris1 = grup.take(3).joinToString(" ")
                    val baris2 = grup.drop(3).joinToString(" ")
                    out.write("$baris1\n".toByteArray(StandardCharsets.UTF_8))
                    out.write("$baris2\n".toByteArray(StandardCharsets.UTF_8))
                } else {
                    out.write("$isiToken\n".toByteArray(StandardCharsets.UTF_8))
                }
                out.write(besarOff)
            } else {
                out.write("$baris\n".toByteArray(StandardCharsets.UTF_8))
            }
        }

        // Feed 2 baris saja agar pas di gerigi sobekan & hemat kertas
        out.write(byteArrayOf(0x0A, 0x0A))
        return out.toByteArray()
    }

    private fun groupLinesByY(lines: List<Text.Line>, factor: Double = 0.75): MutableList<MutableList<Text.Line>> {
        val avgHeight = lines.mapNotNull { it.boundingBox?.height() }.average()
        val yTolerance = if (avgHeight.isNaN() || avgHeight <= 0) 28 else (avgHeight * factor).toInt().coerceAtLeast(12)
        val groupedRows = mutableListOf<MutableList<Text.Line>>()
        for (line in lines) {
            val rowY = line.boundingBox?.centerY() ?: 0
            val existingRow = groupedRows.find { row ->
                val refY = row.first().boundingBox?.centerY() ?: 0
                kotlin.math.abs(rowY - refY) <= yTolerance
            }
            if (existingRow != null) {
                existingRow.add(line)
            } else {
                groupedRows.add(mutableListOf(line))
            }
        }
        return groupedRows
    }

    private fun isWatermarkMurni(t: String): Boolean {
        val clean = t.replace(" ", "").lowercase()
        val daftarWatermark = listOf(
            "sshop", "ssho", "sshoee", "sshof", "spay", "pay", "ee",
            "shopeepay", "shopecpay", "opeepay", "shopee", "s"
        )
        return daftarWatermark.contains(clean) || clean.length <= 1
    }

    private fun bersihkanWatermark(text: String): String {
        val daftarHapus = listOf(
            "SShope", "SShoee", "SShof", "ShopecPay", "opeePay", "opeePaY", "SPay"
        )
        var hasil = text.trim()
        for (w in daftarHapus) {
            hasil = hasil.replace(w, "", ignoreCase = true)
        }
        return hasil.replace(Regex("\\s+"), " ").trim()
    }

    private fun ambilAngka(teks: String): Long {
        val hanyaDigit = teks.replace(Regex("[^0-9]"), "")
        return hanyaDigit.toLongOrNull() ?: 0L
    }

    private fun formatRupiah(nominal: Long): String {
        val str = nominal.toString()
        val sb = StringBuilder()
        var count = 0
        for (i in str.length - 1 downTo 0) {
            sb.append(str[i])
            count++
            if (count % 3 == 0 && i != 0) {
                sb.append('.')
            }
        }
        return "Rp" + sb.reverse().toString()
    }

    private fun formatLeftRight(left: String, right: String, width: Int): String {
        val totalLen = left.length + right.length
        return if (totalLen + 1 <= width) {
            "$left${" ".repeat(width - totalLen)}$right"
        } else {
            "$left\n${right.padStart(width)}"
        }
    }

    private fun centerText(text: String, width: Int = maxCharsPerLine): String {
        if (text.length >= width) return text.take(width)
        return " ".repeat((width - text.length) / 2) + text
    }

    private fun wrapText(text: String, width: Int): String {
        if (text.length <= width) return text
        val result = StringBuilder()
        var current = text
        while (current.length > width) {
            val splitIndex = current.lastIndexOf(' ', width).takeIf { it > 0 } ?: width
            result.appendLine(current.substring(0, splitIndex).trim())
            current = current.substring(splitIndex).trim()
        }
        if (current.isNotEmpty()) result.append(current)
        return result.toString()
    }
}
