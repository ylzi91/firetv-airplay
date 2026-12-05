package io.github.ylzi91.fuocoariatv

import android.content.Context
import java.security.SecureRandom

/** Identità del ricevitore: generata al primo avvio e poi sempre uguale. */
class ReceiverIdentity(context: Context) {

    private val prefs = context.getSharedPreferences("identity", Context.MODE_PRIVATE)

    /** Indirizzo "MAC" casuale: Android non lascia leggere in modo affidabile quello vero. */
    val hardwareAddress: ByteArray = stored("hwaddr", 6) { bytes ->
        // amministrato localmente (bit 1 acceso) e unicast (bit 0 spento)
        bytes[0] = ((bytes[0].toInt() and 0xFC) or 0x02).toByte()
    }

    private fun stored(key: String, size: Int, adjust: (ByteArray) -> Unit): ByteArray {
        prefs.getString(key, null)
            ?.takeIf { it.length == size * 2 }
            ?.let { hex -> return hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }
        val bytes = ByteArray(size)
        SecureRandom().nextBytes(bytes)
        adjust(bytes)
        prefs.edit().putString(key, bytes.toHex()).apply()
        return bytes
    }
}

fun ByteArray.toHex(separator: String = ""): String = joinToString(separator) { "%02x".format(it) }
