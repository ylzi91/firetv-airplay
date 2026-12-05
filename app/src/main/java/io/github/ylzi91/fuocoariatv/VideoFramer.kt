package io.github.ylzi91.fuocoariatv

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import kotlin.math.min
import kotlin.math.roundToInt

enum class FramingMode { AUTO, ORIGINAL, ZOOM }

/**
 * Posiziona il video sullo schermo. Se il dispositivo ha uno schermo di forma diversa dalla TV
 * (un iPad, per esempio), un video 16:9 a tutto schermo arriva già incorniciato da bande nere dentro
 * l'immagine duplicata. In modalità automatica le bande vengono riconosciute guardando una copia
 * ridotta dell'immagine, e il video è ingrandito fino a riempire la TV; quando nelle bande ricompare
 * qualcosa (per esempio i comandi del lettore) si torna all'immagine intera.
 * Si usa solo dal thread principale.
 */
class VideoFramer(context: Context, private val video: SurfaceView) {

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())

    var mode = FramingMode.values().getOrElse(prefs.getInt(PREF_MODE, 0)) { FramingMode.AUTO }
        private set

    var showing = false
        private set

    private var width = 0
    private var height = 0
    private var zoomed = false // deciso dal riconoscimento automatico
    private var zoomVotes = 0
    private var fitVotes = 0
    private var copy: Bitmap? = null
    private var copying = false

    private val check = object : Runnable {
        override fun run() {
            if (!showing) return
            if (mode == FramingMode.AUTO) sample()
            handler.postDelayed(this, CHECK_EVERY_MS)
        }
    }

    /** C'è un'immagine di queste dimensioni. */
    fun show(newWidth: Int, newHeight: Int) {
        if (newWidth <= 0 || newHeight <= 0) return
        if (newWidth != width || newHeight != height) {
            width = newWidth
            height = newHeight
            resetDetection()
        }
        apply()
        if (!showing) {
            showing = true
            handler.postDelayed(check, CHECK_EVERY_MS)
        }
    }

    fun hide() {
        showing = false
        handler.removeCallbacks(check)
        resetDetection()
    }

    fun nextMode(): FramingMode {
        mode = FramingMode.values()[(mode.ordinal + 1) % FramingMode.values().size]
        prefs.edit().putInt(PREF_MODE, mode.ordinal).apply()
        resetDetection()
        if (showing) apply()
        Log.i(TAG, "Formato: modalità $mode")
        return mode
    }

    private fun resetDetection() {
        zoomed = false
        zoomVotes = 0
        fitVotes = 0
    }

    private fun apply() {
        val screen = video.parent as View
        if (screen.width == 0 || width == 0) return
        val zoom = when (mode) {
            FramingMode.AUTO -> zoomed
            FramingMode.ZOOM -> bars() != null
            FramingMode.ORIGINAL -> false
        }
        // la parte che deve stare per intero sullo schermo: tutta l'immagine, o il 16:9 che contiene
        val keptWidth = if (zoom) min(width.toFloat(), height * SCREEN_ASPECT) else width.toFloat()
        val keptHeight = if (zoom) min(height.toFloat(), width / SCREEN_ASPECT) else height.toFloat()
        // ingrandendo si sconfina di un soffio, per non lasciare un filo nero sul bordo
        val scale = min(screen.width / keptWidth, screen.height / keptHeight) * (if (zoom) ZOOM_MARGIN else 1f)
        val newWidth = (width * scale).roundToInt()
        val newHeight = (height * scale).roundToInt()
        val current = video.layoutParams
        if (current.width == newWidth && current.height == newHeight) return
        video.layoutParams = FrameLayout.LayoutParams(newWidth, newHeight, Gravity.CENTER)
        Log.i(TAG, "Video ${width}x$height mostrato a ${newWidth}x$newHeight${if (zoom) " (ingrandito)" else ""}")
    }

    /** Dove starebbero le bande se l'immagine contenesse un 16:9; null se non può contenerne di utili. */
    private fun bars(): Bars? {
        if (width <= height) return null // dispositivo in verticale
        val aspect = width.toFloat() / height
        return when {
            aspect < SCREEN_ASPECT * 0.97f -> Bars(aboveAndBelow = true, size = (1 - aspect / SCREEN_ASPECT) / 2)
            aspect > SCREEN_ASPECT * 1.03f -> Bars(aboveAndBelow = false, size = (1 - SCREEN_ASPECT / aspect) / 2)
            else -> null
        }
    }

    private class Bars(val aboveAndBelow: Boolean, val size: Float)

    private fun sample() {
        val expected = bars() ?: return
        if (copying || !video.holder.surface.isValid) return
        val sampleHeight = (SAMPLE_WIDTH * height / width).coerceAtLeast(1)
        val bitmap = copy?.takeIf { it.height == sampleHeight }
            ?: Bitmap.createBitmap(SAMPLE_WIDTH, sampleHeight, Bitmap.Config.ARGB_8888).also { copy = it }
        val sampledWidth = width
        val sampledHeight = height
        copying = true
        try {
            // copia il contenuto della Surface, quindi non risente dell'ingrandimento in corso
            PixelCopy.request(video, bitmap, { result ->
                copying = false
                val unchanged = showing && width == sampledWidth && height == sampledHeight
                if (result == PixelCopy.SUCCESS && unchanged && mode == FramingMode.AUTO) judge(bitmap, expected)
            }, handler)
        } catch (e: IllegalArgumentException) {
            copying = false // la Surface non ha ancora un'immagine
        }
    }

    private fun judge(bitmap: Bitmap, expected: Bars) {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val length = if (expected.aboveAndBelow) bitmap.height else bitmap.width

        /** Quota di pixel non neri nella striscia fra le due frazioni, misurate attraverso le bande. */
        fun picture(from: Float, to: Float): Float {
            var lit = 0
            var total = 0
            for (line in (from * length).roundToInt() until (to * length).roundToInt()) {
                val across = if (expected.aboveAndBelow) bitmap.width else bitmap.height
                for (i in 0 until across) {
                    val pixel = if (expected.aboveAndBelow) pixels[line * bitmap.width + i] else pixels[i * bitmap.width + line]
                    if (isLit(pixel)) lit++
                    total++
                }
            }
            return if (total == 0) 0f else lit.toFloat() / total
        }

        val size = expected.size
        // sul bordo inferiore si ignora l'indicatore Home di iPhone e iPad
        val ignored = if (expected.aboveAndBelow) HOME_INDICATOR else 0f
        val first = picture(0f, size * 0.9f)
        val second = picture(1 - size * 0.9f, 1 - ignored)
        val middle = picture(size + 0.01f, 1 - size - 0.01f)

        if (first > BARS_IN_USE || second > BARS_IN_USE) {
            zoomVotes = 0
            fitVotes++
        } else if (first < BARS_EMPTY && second < BARS_EMPTY && middle > SOMETHING_TO_SEE) {
            fitVotes = 0
            zoomVotes++
        } // altrimenti (scena tutta buia, dubbio) si lascia com'è

        if (!zoomed && zoomVotes >= VOTES_TO_ZOOM) {
            zoomed = true
            apply()
        } else if (zoomed && fitVotes >= VOTES_TO_FIT) {
            zoomed = false
            apply()
        }
    }

    private fun isLit(pixel: Int): Boolean =
        (pixel shr 16 and 0xFF) > BLACK_LEVEL || (pixel shr 8 and 0xFF) > BLACK_LEVEL || (pixel and 0xFF) > BLACK_LEVEL

    private companion object {
        const val TAG = "AirPlayRx"
        const val PREF_MODE = "framing"
        const val SCREEN_ASPECT = 16f / 9f
        const val ZOOM_MARGIN = 1.004f
        const val CHECK_EVERY_MS = 350L
        const val SAMPLE_WIDTH = 256
        const val BLACK_LEVEL = 28
        const val BARS_EMPTY = 0.005f
        const val BARS_IN_USE = 0.015f
        const val SOMETHING_TO_SEE = 0.04f
        const val HOME_INDICATOR = 0.025f
        const val VOTES_TO_ZOOM = 3 // circa un secondo
        const val VOTES_TO_FIT = 2
    }
}
