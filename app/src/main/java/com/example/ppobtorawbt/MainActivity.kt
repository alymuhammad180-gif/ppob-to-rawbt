package com.example.ppobtorawbt

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.nio.charset.StandardCharsets

class MainActivity : AppCompatActivity() {

    private lateinit var etPreview: EditText
    private lateinit var btnPilihGambar: Button
    private lateinit var btnCetak: Button

    // Lebar standar printer thermal 58mm
    private val maxCharsPerLine = 32

    // Biaya admin toko otomatis (ubah angkanya sesuai keinginan)
    private val biayaAdmin = 2000L

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { prosesGambarOcr(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_main)

            etPreview = findViewById(R.id.etPreview)
            btnPilihGambar = findViewById(R.id.btnPilihGambar)
            btnCetak = findViewById(R.id.btnCetak)

            btnPilihGambar.setOnClickListener {
                pickImageLauncher.launch("image/*")
            }

            btnCetak.setOnClickListener {
                val teksSiapCetak = etPreview.text.toString()
                if (teksSiapCetak.isBlank()) {
                    Toast.makeText(this, "Tidak ada teks untuk dicetak", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                kirimKeRawBt(teksSiapCetak)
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
        if (intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true) {
            val imageUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }

            if (imageUri != null) {
                prosesGambarOcr(imageUri)
            } else {
                Toast.makeText(this, "Gagal mengambil gambar", Toast.LENGTH_SHORT).show()
            }
        }
    }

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

        allLines.sortBy { it.boundingBox?.centerY() ?: 0 }

        // 1. Batas ATAS
        var startY = Int.MIN_VALUE
        for (line in allLines) {
            val t = line.text.trim()
            if (t.contains("Berhasil", ignoreCase = true) ||
                t.contains("Waktu Selesai", ignoreCase = true) ||
                t.contains("Gagal", ignoreCase = true) ||
                t.contains("Diproses", ignoreCase = true)
            ) {
                startY = (line.boundingBox?.top ?: 0) - 20
                break
            }
        }

        // 2. Batas BAWAH
        var endY = Int.MAX_VALUE
        for (line in allLines) {
            val t = line.text.trim()
            if (t.contains("Download Aplikasi", ignoreCase = true) ||
                t.contains("Pasti Gratis", ignoreCase = true) ||
                t.contains("Download on the", ignoreCase = true) ||
                t.contains("App Store", ignoreCase = true) ||
                t.contains("Google Play", ignoreCase = true) ||
                t.contains("telah berizin", ignoreCase = true) ||
                t.contains("PT Airpay", ignoreCase = true)
            ) {
                endY = (line.boundingBox?.top ?: Int.MAX_VALUE) - 10
                break
            }
        }

        // 3. Filter area kotak merah & buang watermark
        val filteredLines = allLines.filter { line ->
            val y = line.boundingBox?.centerY() ?: 0
            val inBox = y in startY..endY
            val clean = bersihkanWatermark(line.text)
            inBox && clean.isNotBlank() && !isWatermarkMurni(clean)
        }

        // 4. Deteksi judul struk otomatis
        val fullTextUpper = filteredLines.joinToString(" ") { it.text }.uppercase()
        val judulStruk = when {
            fullTextUpper.contains("DANA") -> "STRUK TOP UP DANA"
            fullTextUpper.contains("OVO") -> "STRUK TOP UP OVO"
            fullTextUpper.contains("GOPAY") || fullTextUpper.contains("GO-PAY") -> "STRUK TOP UP GOPAY"
            fullTextUpper.contains("SHOPEEPAY") -> "STRUK TOP UP SHOPEEPAY"
            fullTextUpper.contains("LINKAJA") -> "STRUK TOP UP LINKAJA"
            fullTextUpper.contains("PLN") || fullTextUpper.contains("TOKEN") || fullTextUpper.contains("STROOM") -> "STRUK TOKEN PLN"
            fullTextUpper.contains("PDAM") -> "STRUK BAYAR PDAM"
            fullTextUpper.contains("BPJS") -> "STRUK BAYAR BPJS"
            fullTextUpper.contains("PULSA") -> "STRUK ISI PULSA"
            fullTextUpper.contains("TRANSFER") || fullTextUpper.contains("KIRIM KE") -> "STRUK TRANSFER"
            else -> "STRUK PEMBAYARAN PPOB"
        }

        // 5. Kelompokkan baris kiri-kanan
        val avgHeight = filteredLines.mapNotNull { it.boundingBox?.height() }.average()
        val yTolerance = if (avgHeight.isNaN() || avgHeight <= 0) 28 else (avgHeight * 0.75).toInt()

        val groupedRows = mutableListOf<MutableList<Text.Line>>()
        for (line in filteredLines) {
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

        // 6. Ekstrak field agar bisa disusun sesuai urutan yang diinginkan
        var status = ""
        var waktu = ""
        var kirimKe = ""
        var tujuanAkun = ""
        val orderSnLines = mutableListOf<String>()
        var metodeBayar = ""
        var nominalAsli = 0L

        var skipNextRp = false
        var sedangBacaOrderSn = false

        for (row in groupedRows) {
            row.sortBy { it.boundingBox?.left ?: 0 }
            val teksBaris = row.map { bersihkanWatermark(it.text) }.filter { it.isNotBlank() }
            if (teksBaris.isEmpty()) continue

            val gabung = teksBaris.joinToString(" ")

            // Lewati "Jumlah Kirim Uang Shope" beserta nominal di bawahnya
            if (gabung.contains("Jumlah Kirim Uang", ignoreCase = true)) {
                skipNextRp = true
                sedangBacaOrderSn = false
                continue
            }
            if (skipNextRp) {
                skipNextRp = false
                if (gabung.contains("Rp", ignoreCase = true)) continue
            }

            // Lewati "Rincian Referensi"
            if (gabung.contains("Rincian Referensi", ignoreCase = true)) {
                sedangBacaOrderSn = false
                continue
            }

            // Ambil baris lanjutan Order SN (misal YCOW2UYVT3)
            if (sedangBacaOrderSn && teksBaris.size == 1 && !gabung.contains(" ")) {
                orderSnLines.add(gabung)
                continue
            } else if (sedangBacaOrderSn && teksBaris.size > 1) {
                sedangBacaOrderSn = false
            }

            when {
                gabung.equals("Berhasil", ignoreCase = true) -> {
                    status = "Berhasil"
                }
                gabung.startsWith("Waktu Selesai:", ignoreCase = true) -> {
                    waktu = gabung.substringAfter(":").trim()
                }
                teksBaris.size >= 2 && teksBaris[0].equals("Kirim Ke", ignoreCase = true) -> {
                    kirimKe = teksBaris.drop(1).joinToString(" ")
                }
                gabung.startsWith("DANA", ignoreCase = true) ||
                    gabung.startsWith("OVO", ignoreCase = true) ||
                    gabung.startsWith("GOPAY", ignoreCase = true) -> {
                    tujuanAkun = gabung.replace(Regex(":\\s*"), ": ").trim()
                }
                teksBaris.size >= 2 && teksBaris[0].contains("Metode Pembayaran", ignoreCase = true) -> {
                    metodeBayar = teksBaris.drop(1).joinToString(" ")
                }
                teksBaris.size >= 2 && teksBaris[0].contains("Jumlah Pembayaran", ignoreCase = true) -> {
                    nominalAsli = ambilAngka(teksBaris[1])
                }
                gabung.contains("Order SN", ignoreCase = true) -> {
                    sedangBacaOrderSn = true
                    if (teksBaris.size >= 2) {
                        orderSnLines.add(teksBaris.drop(1).joinToString(" "))
                    }
                }
            }
        }

        // 7. Susun hasil cetak sesuai urutan yang Anda minta
        val sb = StringBuilder()
        sb.appendLine(centerText("KEDAI LAMPUNG"))
        sb.appendLine(centerText(judulStruk))
        sb.appendLine("-".repeat(maxCharsPerLine))

        if (status.isNotEmpty()) {
            sb.appendLine(formatLeftRight("Status", status, maxCharsPerLine))
        }
        if (waktu.isNotEmpty()) {
            sb.appendLine(formatLeftRight("Waktu", waktu, maxCharsPerLine))
        }
        sb.appendLine("-".repeat(maxCharsPerLine))

        // Bagian Kirim Ke, DANA: di kiri & nomor di kanan, Order SN di bawah DANA
        if (kirimKe.isNotEmpty()) {
            sb.appendLine(formatLeftRight("Kirim Ke", kirimKe.trim(), maxCharsPerLine))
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
            for (sn in orderSnLines) {
                sb.appendLine(wrapText(sn.trim(), maxCharsPerLine))
            }
        }

        sb.appendLine() // Jarak kosong sebelum Metode Bayar

        // Bagian Metode Bayar, Biaya Admin, Total Bayar
        if (metodeBayar.isNotEmpty()) {
            sb.appendLine(formatLeftRight("Metode Bayar", metodeBayar, maxCharsPerLine))
        }
        if (nominalAsli > 0L) {
            val totalBayar = nominalAsli + biayaAdmin
            sb.appendLine(formatLeftRight("Biaya Admin", formatRupiah(biayaAdmin), maxCharsPerLine))
            sb.appendLine(formatLeftRight("Total Bayar", formatRupiah(totalBayar), maxCharsPerLine))
        }

        sb.appendLine("-".repeat(maxCharsPerLine))
        sb.appendLine(centerText("TERIMA KASIH"))
        sb.appendLine("\n\n")

        return sb.toString()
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

    private fun kirimKeRawBt(teks: String) {
        try {
            val bytes = teks.toByteArray(StandardCharsets.UTF_8)
            val base64Str = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val uri = Uri.parse("rawbt:base64,$base64Str")

            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage("ru.a402d.rawbtprinter")
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Pastikan aplikasi RawBT sudah terinstal!",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
