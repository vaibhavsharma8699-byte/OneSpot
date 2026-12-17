package com.onespot.launcher

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import java.util.Locale

object ContactActionHelper {

    private const val WHATSAPP_PKG = "com.whatsapp"
    private const val WHATSAPP_BIZ_PKG = "com.whatsapp.w4b"
    private const val GOOGLE_MESSAGES_PKG = "com.google.android.apps.messaging"
    private const val WA_VOIP_MIME = "vnd.android.cursor.item/vnd.whatsapp.voip.call"

    fun callOnWhatsApp(context: Context, name: String, rawNumber: String): Boolean {
        val voipId = findWhatsAppVoipDataId(context, name, rawNumber)
        if (voipId != null) {
            val uri = ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, voipId)
            for (pkg in listOf(WHATSAPP_PKG, WHATSAPP_BIZ_PKG)) {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, WA_VOIP_MIME)
                    setPackage(pkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (tryStart(context, intent)) return true
            }
        }
        return textOnWhatsApp(context, rawNumber)
    }

    fun textOnWhatsApp(context: Context, rawNumber: String): Boolean {
        val waPhone = formatForWhatsApp(context, rawNumber) ?: return false
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$waPhone")
        for (pkg in listOf(WHATSAPP_PKG, WHATSAPP_BIZ_PKG, null)) {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                if (pkg != null) setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStart(context, intent)) return true
        }
        return false
    }

    fun textOnGoogleMessages(context: Context, rawNumber: String): Boolean {
        val sanitized = rawNumber.replace(Regex("[^0-9+*#-]"), "")
        if (sanitized.isBlank()) return false
        val uri = Uri.parse("smsto:${Uri.encode(sanitized)}")
        for (pkg in listOf(GOOGLE_MESSAGES_PKG, null)) {
            val intent = Intent(Intent.ACTION_SENDTO, uri).apply {
                if (pkg != null) setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStart(context, intent)) return true
        }
        return false
    }

    private fun tryStart(context: Context, intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun findWhatsAppVoipDataId(context: Context, name: String, rawNumber: String): Long? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) return null

        val targetTail = rawNumber.filter { it.isDigit() }.takeLast(10)
        try {
            val projection = arrayOf(
                ContactsContract.Data._ID,
                ContactsContract.Data.DISPLAY_NAME,
                ContactsContract.Data.DATA1,
                ContactsContract.Data.DATA3
            )
            val selection = "${ContactsContract.Data.MIMETYPE} = ?"
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                projection,
                selection,
                arrayOf(WA_VOIP_MIME),
                null
            )?.use { c ->
                var nameMatchId: Long? = null
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val disp = c.getString(1).orEmpty()
                    val d1 = c.getString(2).orEmpty().filter { it.isDigit() }
                    val d3 = c.getString(3).orEmpty().filter { it.isDigit() }
                    if (targetTail.length >= 7 && (d1.endsWith(targetTail) || d3.endsWith(targetTail))) {
                        return id
                    }
                    if (nameMatchId == null && disp.equals(name, ignoreCase = true)) {
                        nameMatchId = id
                    }
                }
                return nameMatchId
            }
        } catch (_: Throwable) {
        }
        return null
    }

    private fun formatForWhatsApp(context: Context, rawNumber: String): String? {
        val trimmed = rawNumber.trim()
        val digits = trimmed.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        if (trimmed.startsWith("+")) return digits
        if (digits.startsWith("00") && digits.length > 4) return digits.drop(2)

        val local10 = if (digits.startsWith("0") && digits.length == 11) digits.drop(1) else digits
        if (local10.length == 10) {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            val country = (tm?.networkCountryIso?.takeIf { it.isNotBlank() }
                ?: Locale.getDefault().country).uppercase(Locale.US)
            val cc = when (country) {
                "IN" -> "91"
                "US", "CA" -> "1"
                "GB" -> "44"
                "AU" -> "61"
                "AE" -> "971"
                "SG" -> "65"
                else -> ""
            }
            return "$cc$local10"
        }
        return digits
    }
}
