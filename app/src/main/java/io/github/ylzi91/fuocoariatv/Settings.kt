package io.github.ylzi91.fuocoariatv

import android.content.Context

/** Le scelte dell'utente e i dispositivi che hanno già superato il PIN. Tutto resta sulla Fire TV. */
class Settings(context: Context) {

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Chiedere il PIN ai dispositivi nuovi. Attivo se non si sceglie diversamente. */
    var requirePin: Boolean
        get() = prefs.getBoolean(KEY_PIN, true)
        set(value) = prefs.edit().putBoolean(KEY_PIN, value).apply()

    fun isPaired(publicKey: String): Boolean = publicKey in paired()

    @Synchronized
    fun remember(publicKey: String) {
        prefs.edit().putStringSet(KEY_PAIRED, paired() + publicKey).apply()
    }

    private fun paired(): Set<String> = prefs.getStringSet(KEY_PAIRED, null) ?: emptySet()

    private companion object {
        const val KEY_PIN = "require_pin"
        const val KEY_PAIRED = "paired_devices"
    }
}
