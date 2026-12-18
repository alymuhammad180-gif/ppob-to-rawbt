package com.example.ppobtorawbt

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.nio.charset.StandardCharsets
import java.util.UUID

class PrintProxyActivity : AppCompatActivity() {

    private val prefsName = "bt_printer_prefs"
    private val keyPrinterAddress = "printer_address"
    private val sppUuid: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Jika menerima perintah rawbt: dari aplikasi POS
        if (intent?.action == Intent.ACTION_VIEW &&
            intent.data?.scheme.equals("rawbt", ignoreCase = true)
        ) {
            val rawUriString = intent.dataString ?: run {
                finish()
                return
            }

            try {
                val bytes = if (rawUriString.startsWith("rawbt:base64,", ignoreCase = true)) {
                    val base64Data = rawUriString.substring("rawbt:base64,".length)
                    Base64.decode(base64Data, Base64.DEFAULT)
                } else {
                    val plainText = Uri.decode(rawUriString.removePrefix("rawbt:"))
                    plainText.toByteArray(StandardCharsets.UTF_8)
                }

                // Cek izin Bluetooth (Android 12+)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val connectGranted = ContextCompat.checkSelfPermission(
                        this, Manifest.permission.BLUETOOTH_CONNECT
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!connectGranted) {
                        Toast.makeText(
                            this,
                            "Buka aplikasi PPOB to RawBT dulu untuk memberi izin Bluetooth",
                            Toast.LENGTH_LONG
                        ).show()
                        finish()
                        return
                    }
                }

                val savedAddress = getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                    .getString(keyPrinterAddress, null)

                if (savedAddress.isNullOrBlank()) {
                    Toast.makeText(
                        this,
                        "Printer belum dipilih. Buka PPOB to RawBT lalu tekan tahan tombol Cetak",
                        Toast.LENGTH_LONG
                    ).show()
                    finish()
                    return
                }

                val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                val adapter = manager?.adapter
                if (adapter == null || !adapter.isEnabled) {
                    Toast.makeText(this, "Nyalakan Bluetooth terlebih dahulu", Toast.LENGTH_SHORT).show()
                    finish()
                    return
                }

                // Cetak langsung di background tanpa menahan layar
                cetakLangsung(adapter, savedAddress, bytes)
            } catch (e: Exception) {
                Toast.makeText(this, "Gagal membaca data cetak: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        // Langsung tutup seketika agar layar POS tidak berpindah
        finish()
        overridePendingTransition(0, 0)
    }

    @SuppressLint("MissingPermission")
    private fun cetakLangsung(adapter: BluetoothAdapter, address: String, bytes: ByteArray) {
        val appCtx = applicationContext
        Toast.makeText(appCtx, "Mencetak struk...", Toast.LENGTH_SHORT).show()

        Thread {
            var socket: BluetoothSocket? = null
            try {
                val device = adapter.getRemoteDevice(address)
                socket = device.createRfcommSocketToServiceRecord(sppUuid)
                adapter.cancelDiscovery()
                socket.connect()

                val out = socket.outputStream
                out.write(bytes)
                out.flush()
                Thread.sleep(300)
            } catch (e: Exception) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(
                        appCtx,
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
}
