package io.github.ylzi91.fuocoariatv

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Decodifica l'H.264 (formato Annex B) ricevuto da UxPlay e lo disegna sulla Surface.
 * MediaCodec lavora in modalità asincrona e tutto avviene su un unico thread. Il decoder viene
 * ricreato quando cambiano SPS/PPS, cioè quando cambia la risoluzione (per esempio ruotando).
 *
 * [onPicture] comunica le dimensioni dell'immagine quando compare il primo fotogramma e quando
 * cambiano; [onStopped] segue ogni chiamata a [stop].
 */
class VideoDecoder(
    private val onPicture: (width: Int, height: Int) -> Unit,
    private val onStopped: () -> Unit,
) {
    private val thread = HandlerThread("airplay-video", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)

    // tutto quello che segue si usa solo sul thread del decoder
    private var surface: Surface? = null
    private var codec: MediaCodec? = null
    private var parameters: ByteArray? = null // SPS + PPS in uso
    private val pending = ArrayDeque<ByteArray>()
    private val freeInputs = ArrayDeque<Int>()
    private var hintWidth = 1920
    private var hintHeight = 1080
    private var width = 0
    private var height = 0
    private var onScreen = false

    // statistiche dall'ultimo resoconto
    private var framesIn = 0
    private var framesOut = 0
    private var delaySumUs = 0L
    private var delayMaxUs = 0L
    private var reported = 0
    private var lastReport = 0L

    /** Con null torna solo dopo aver rilasciato il decoder: la Surface sta per sparire. */
    fun setSurface(newSurface: Surface?) {
        val done = CountDownLatch(1)
        handler.post {
            if (newSurface !== surface) {
                release()
                surface = newSurface
            }
            done.countDown()
        }
        if (newSurface == null) done.await(1, TimeUnit.SECONDS)
    }

    fun setSizeHint(newWidth: Int, newHeight: Int) {
        handler.post {
            if (newWidth > 0 && newHeight > 0) {
                hintWidth = newWidth
                hintHeight = newHeight
            }
        }
    }

    /** [data] contiene un fotogramma; l'array passa al decoder, che non lo copia subito. */
    fun submit(data: ByteArray) {
        handler.post { guard { accept(data) } }
    }

    /** Fine della duplicazione. */
    fun stop() {
        handler.post {
            if (framesIn > 0) report()
            release()
            onScreen = false
            onStopped()
        }
    }

    fun shutdown() {
        handler.post { release() }
        thread.quitSafely()
    }

    private fun accept(data: ByteArray) {
        if (!isStartCode(data, 0)) return // pacchetto che UxPlay non è riuscito a decifrare
        parameterSets(data)?.let { (sps, pps) ->
            if (codec == null || parameters?.contentEquals(sps + pps) != true) configure(sps, pps)
        }
        if (codec == null) return // si aspetta un fotogramma con SPS e PPS
        pending.addLast(data)
        if (pending.size > MAX_PENDING) {
            Log.w(TAG, "Il decoder non tiene il passo (${pending.size} fotogrammi in coda): lo riavvio")
            release()
            return
        }
        feed()
    }

    private fun configure(sps: ByteArray, pps: ByteArray) {
        release()
        val target = surface?.takeIf { it.isValid } ?: return
        val format = MediaFormat.createVideoFormat(MIME, hintWidth, hintHeight).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(sps))
            setByteBuffer("csd-1", ByteBuffer.wrap(pps))
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_SIZE)
            setInteger(MediaFormat.KEY_PRIORITY, 0) // tempo reale
            setInteger("vdec-lowlatency", 1) // chiave dei decoder Fire TV, ignorata altrove
        }
        val decoder = MediaCodec.createDecoderByType(MIME)
        try {
            decoder.setCallback(callback, handler)
            decoder.configure(format, target, null, 0)
            decoder.start()
        } catch (e: Exception) {
            decoder.release()
            throw e
        }
        codec = decoder
        parameters = sps + pps
        Log.i(TAG, "Decoder ${decoder.name} avviato (indicazione ${hintWidth}x$hintHeight)")
    }

    private fun feed() {
        val decoder = codec ?: return
        while (pending.isNotEmpty() && freeInputs.isNotEmpty()) {
            val index = freeInputs.removeFirst()
            val frame = pending.removeFirst()
            val buffer = decoder.getInputBuffer(index) ?: continue
            if (frame.size > buffer.capacity()) {
                Log.w(TAG, "Fotogramma troppo grande (${frame.size} byte), scartato")
                freeInputs.addFirst(index)
                continue
            }
            buffer.clear()
            buffer.put(frame)
            // l'orario di ingresso serve a misurare il ritardo del decoder
            decoder.queueInputBuffer(index, 0, frame.size, System.nanoTime() / 1000, 0)
            framesIn++
        }
    }

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(source: MediaCodec, index: Int) {
            if (source !== codec) return
            freeInputs.addLast(index)
            guard { feed() }
        }

        override fun onOutputBufferAvailable(source: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            if (source !== codec) return
            guard {
                source.releaseOutputBuffer(index, true) // subito a schermo
                val delay = System.nanoTime() / 1000 - info.presentationTimeUs
                framesOut++
                delaySumUs += delay
                delayMaxUs = maxOf(delayMaxUs, delay)
                if (!onScreen && width > 0) {
                    onScreen = true
                    onPicture(width, height)
                }
                if (SystemClock.elapsedRealtime() - lastReport > REPORT_EVERY_MS) report()
            }
        }

        override fun onOutputFormatChanged(source: MediaCodec, format: MediaFormat) {
            if (source !== codec) return
            // la parte utile dell'immagine è il rettangolo di ritaglio, quando c'è
            width = if (format.containsKey("crop-right")) {
                format.getInteger("crop-right") - format.getInteger("crop-left") + 1
            } else {
                format.getInteger(MediaFormat.KEY_WIDTH)
            }
            height = if (format.containsKey("crop-bottom")) {
                format.getInteger("crop-bottom") - format.getInteger("crop-top") + 1
            } else {
                format.getInteger(MediaFormat.KEY_HEIGHT)
            }
            Log.i(TAG, "Immagine decodificata: ${width}x$height")
            if (onScreen) onPicture(width, height)
        }

        override fun onError(source: MediaCodec, e: MediaCodec.CodecException) {
            if (source !== codec) return
            Log.e(TAG, "Errore del decoder", e)
            release()
        }
    }

    private fun report() {
        val average = if (framesOut > reported) delaySumUs / (framesOut - reported) / 1000 else 0
        Log.i(
            TAG,
            "Video: $framesIn in ingresso, $framesOut mostrati, ritardo del decoder medio $average ms " +
                "(max ${delayMaxUs / 1000} ms), ${pending.size} in coda",
        )
        reported = framesOut
        delaySumUs = 0
        delayMaxUs = 0
        lastReport = SystemClock.elapsedRealtime()
    }

    private fun release() {
        codec?.let { old ->
            codec = null
            runCatching { old.stop() }
            runCatching { old.release() }
        }
        parameters = null
        pending.clear()
        freeInputs.clear()
        width = 0
        height = 0
        framesIn = 0
        framesOut = 0
        reported = 0
        delaySumUs = 0
        delayMaxUs = 0
    }

    /** MediaCodec segnala i guasti con eccezioni: si butta il decoder e si riparte al prossimo SPS. */
    private inline fun guard(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.e(TAG, "Decodifica interrotta", e)
            release()
        }
    }

    /** Se il fotogramma inizia con SPS e PPS li restituisce, ognuno con il proprio start code. */
    private fun parameterSets(data: ByteArray): Pair<ByteArray, ByteArray>? {
        if (nalType(data, 0) != NAL_SPS) return null
        val pps = nextStartCode(data, 4)
        if (pps < 0 || nalType(data, pps) != NAL_PPS) return null
        val end = nextStartCode(data, pps + 4).let { if (it < 0) data.size else it }
        return data.copyOfRange(0, pps) to data.copyOfRange(pps, end)
    }

    private fun isStartCode(data: ByteArray, at: Int): Boolean =
        at + 4 <= data.size && data[at].toInt() == 0 && data[at + 1].toInt() == 0 &&
            data[at + 2].toInt() == 0 && data[at + 3].toInt() == 1

    private fun nextStartCode(data: ByteArray, from: Int): Int {
        for (at in from..data.size - 4) if (isStartCode(data, at)) return at
        return -1
    }

    private fun nalType(data: ByteArray, at: Int): Int = if (at + 4 < data.size) data[at + 4].toInt() and 0x1F else -1

    private companion object {
        const val TAG = "AirPlayRx"
        const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        const val NAL_SPS = 7
        const val NAL_PPS = 8
        const val MAX_INPUT_SIZE = 2 * 1024 * 1024
        const val MAX_PENDING = 120 // circa 4 secondi a 30 fps
        const val REPORT_EVERY_MS = 5_000L
    }
}
