package com.onespot.launcher

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiNetworkSuggestion
import android.os.Bundle
import android.provider.Settings
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

sealed class QrPayload {
    data class UpiPayment(val rawUri: String, val vpa: String, val payeeName: String) : QrPayload()
    data class WifiConfig(
        val ssid: String,
        val password: String,
        val security: String,
        val hidden: Boolean
    ) : QrPayload()
    data class WebUrl(val url: String) : QrPayload()
    data class PhoneDial(val number: String) : QrPayload()
    data class PlainText(val text: String) : QrPayload()
}

object QrActionHelper {

    private val SAMSUNG_WALLET_PKGS = listOf(
        "com.samsung.android.spay",
        "com.samsung.android.spaymini"
    )
    private const val GPAY_PKG = "com.google.android.apps.nbu.paisa.user"

    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true
            )
        )
    }

    fun decodeFromImageProxy(image: ImageProxy): String? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val data = ByteArray(buffer.remaining())
        buffer.get(data)

        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride

        // Normalize rowStride if padding bytes are present
        val yData = if (rowStride == width) {
            data
        } else {
            ByteArray(width * height).also { out ->
                for (row in 0 until height) {
                    val srcOffset = row * rowStride
                    val copyLen = minOf(width, data.size - srcOffset)
                    if (copyLen > 0) {
                        System.arraycopy(data, srcOffset, out, row * width, copyLen)
                    }
                }
            }
        }

        val source = PlanarYUVLuminanceSource(
            yData, width, height, 0, 0, width, height, false
        )
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        return try {
            reader.decodeWithState(bitmap).text?.trim()
        } catch (_: Throwable) {
            null
        } finally {
            reader.reset()
        }
    }

    fun parse(raw: String): QrPayload {
        val text = raw.trim()
        val lower = text.lowercase()

        if (lower.startsWith("upi://")) {
            val uri = Uri.parse(text)
            val vpa = uri.getQueryParameter("pa").orEmpty()
            val pn = uri.getQueryParameter("pn").orEmpty()
            return QrPayload.UpiPayment(text, vpa, pn)
        }

        if (lower.startsWith("wifi:")) {
            val ssid = extractWifiField(text, "S")
            val pass = extractWifiField(text, "P")
            val type = extractWifiField(text, "T").uppercase().ifEmpty { "WPA" }
            val hidden = extractWifiField(text, "H").equals("true", ignoreCase = true)
            if (ssid.isNotEmpty()) {
                return QrPayload.WifiConfig(ssid, pass, type, hidden)
            }
        }

        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return QrPayload.WebUrl(text)
        }

        if (lower.startsWith("tel:")) {
            return QrPayload.PhoneDial(text.removePrefix("tel:").trim())
        }

        return QrPayload.PlainText(text)
    }

    private fun extractWifiField(raw: String, key: String): String {
        val regex = Regex("""(?:^|;|WIFI:)$key:((?:\\.|[^;])*)""", RegexOption.IGNORE_CASE)
        val rawVal = regex.find(raw)?.groupValues?.getOrNull(1).orEmpty()
        return rawVal
            .replace("\\;", ";")
            .replace("\\:", ":")
            .replace("\\,", ",")
            .replace("\\\\", "\\")
    }

    fun launchUpiPayment(context: Context, payload: QrPayload.UpiPayment): String? {
        val uri = Uri.parse(payload.rawUri)

        for (pkg in SAMSUNG_WALLET_PKGS) {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStart(context, intent)) return "Samsung Wallet"
        }

        val gpayIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(GPAY_PKG)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, gpayIntent)) return "Google Pay"

        val chooser = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, chooser)) return "UPI App"

        return null
    }

    fun launchWifiSave(context: Context, wifi: QrPayload.WifiConfig): Boolean {
        if (wifi.password.isNotEmpty()) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Wi-Fi Password", wifi.password))
        }

        val builder = WifiNetworkSuggestion.Builder()
            .setSsid(wifi.ssid)
            .setIsHiddenSsid(wifi.hidden)

        if (wifi.password.isNotEmpty() && wifi.security != "NOPASS") {
            if (wifi.security == "WPA3" || wifi.security == "SAE") {
                builder.setWpa3Passphrase(wifi.password)
            } else {
                builder.setWpa2Passphrase(wifi.password)
            }
        }

        val intent = Intent(Settings.ACTION_WIFI_ADD_NETWORKS).apply {
            putParcelableArrayListExtra(
                Settings.EXTRA_WIFI_NETWORK_LIST,
                arrayListOf(builder.build())
            )
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, intent)) return true

        return tryStart(
            context,
            Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun tryStart(context: Context, intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
