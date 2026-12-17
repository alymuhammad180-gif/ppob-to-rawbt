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
                    val hasilRapi = formatVisionTextKe32Karakter(visionText)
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

    private fun formatVisionTextKe32Karakter(visionText: Text): String {
        val allLines = mutableListOf<Text.Line>()
        for (block in visionText.textBlocks) {
            allLines.addAll(block.lines)
        }

        allLines.sortBy { it.boundingBox?.centerY() ?: 0 }

        val groupedRows = mutableListOf<MutableList<Text.Line>>()
        val yTolerance = 18

        for (line in allLines) {
            val box = line.boundingBox ?: continue
            val rowY = box.centerY()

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

        val sb = StringBuilder()

        // --- HEADER TOKO ---
        sb.appendLine(centerText("KEDAI LAMPUNG"))
        sb.appendLine(centerText("STRUK PEMBAYARAN PPOB"))
        sb.appendLine("-".repeat(maxCharsPerLine))

        // --- ISI STRUK ---
        for (row in groupedRows) {
            row.sortBy { it.boundingBox?.left ?: 0 }

            when (row.size) {
                1 -> {
                    sb.appendLine(wrapText(row[0].text.trim(), maxCharsPerLine))
                }
                2 -> {
                    sb.appendLine(formatLeftRight(row[0].text.trim(), row[1].text.trim(), maxCharsPerLine))
                }
                else -> {
                    val gabung = row.joinToString(" ") { it.text.trim() }
                    sb.appendLine(wrapText(gabung, maxCharsPerLine))
                }
            }
        }

        // --- FOOTER TOKO ---
        sb.appendLine("-".repeat(maxCharsPerLine))
        sb.appendLine(centerText("TERIMA KASIH"))
        sb.appendLine("\n\n")

        return sb.toString()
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
