package io.github.ylzi91.fuocoariatv

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Process
import android.util.Log
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs
import kotlin.math.pow

/**
 * Decodifica l'audio (AAC-ELD della duplicazione, AAC-LC) e lo riproduce allineato al video.
 *
 * Ogni pacchetto porta l'ora di cattura sul dispositivo, riportata da UxPlay sull'orologio di [clock].
 * Il video viene mostrato appena arriva: il suo ritardo cattura→schermo ([videoDelayNs]) è l'obiettivo
 * anche per l'audio, allungato solo se i pacchetti audio arrivano troppo tardi per rispettarlo.
 * Un thread scrive senza sosta nell'AudioTrack: il pacchetto quando è il suo momento, altrimenti
 * silenzio; i pacchetti ormai in ritardo vengono saltati.
 */
class AudioPlayer(context: Context, private val clock: () -> Long) {

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
        .build()
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .build()

    @Volatile private var playback: Playback? = null
    @Volatile private var gain = 1f

    /** Ritardo cattura→schermo del video, in nanosecondi. */
    @Volatile var videoDelayNs = DEFAULT_VIDEO_DELAY_NS

    /** Il dispositivo ha aperto il canale audio. */
    @Synchronized
    fun start(compressionType: Int) {
        if (playback?.compressionType == compressionType) return
        stop()
        val codecConfig = when (compressionType) {
            AAC_ELD -> byteArrayOf(0xF8.toByte(), 0xE8.toByte(), 0x50, 0x00) // 44100 Hz stereo, 480 campioni
            AAC_LC -> byteArrayOf(0x12, 0x10)
            else -> {
                Log.w(TAG, "Audio di tipo $compressionType (ALAC o altro) non ancora supportato")
                return
            }
        }
        audioManager.requestAudioFocus(focusRequest)
        playback = Playback(compressionType, codecConfig).also { it.start() }
    }

    fun submit(data: ByteArray, captureNs: Long) {
        playback?.incoming?.add(Packet(data, captureNs, clock()))
    }

    fun flush() {
        playback?.flushRequested = true
    }

    /** Volume AirPlay in decibel: 0 massimo, -30 (o -144) muto. */
    fun setVolume(db: Float) {
        gain = if (db <= -30f) 0f else 10f.pow(db.coerceAtMost(0f) / 20f)
    }

    @Synchronized
    fun stop() {
        val current = playback ?: return
        playback = null
        current.running = false
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    private class Packet(val data: ByteArray, val captureNs: Long, val arrivalNs: Long)

    private class Chunk(val pcm: ByteArray, val captureNs: Long)

    private inner class Playback(val compressionType: Int, private val codecConfig: ByteArray) :
        Thread("airplay-audio") {

        val incoming = ConcurrentLinkedQueue<Packet>()
        @Volatile var running = true
        @Volatile var flushRequested = false

        // da qui in poi tutto si usa solo su questo thread
        private val decoded = ArrayDeque<Chunk>()
        private val silence = ByteArray(SILENCE_FRAMES * FRAME_BYTES)
        private val stamp = AudioTimestamp()
        private val info = MediaCodec.BufferInfo()
        private var written = 0L // fotogrammi audio consegnati all'AudioTrack
        private var delayNs = 0L // ritardo cattura→altoparlante che si sta applicando
        private var catchingUp = false

        // quanto tardi arrivano i pacchetti rispetto alla cattura: massimo sulle ultime due finestre
        private var lagCurrent = Long.MIN_VALUE
        private var lagPrevious = Long.MIN_VALUE
        private var lagWindowStart = 0L

        // dall'ultimo resoconto
        private var played = 0
        private var skipped = 0
        private var silenceFrames = 0L
        private var errorSumNs = 0L
        private var errorCount = 0
        private var received = 0
        private var lastReport = System.nanoTime()
        private var leadNs = 0L

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            var track: AudioTrack? = null
            var decoder: MediaCodec? = null
            try {
                val output = createTrack().also { track = it }
                val codec = createDecoder().also { decoder = it }
                output.play()
                Log.i(TAG, "Audio avviato: decoder ${codec.name}, buffer ${output.bufferSizeInFrames * 1000 / RATE} ms")
                var appliedGain = -1f
                while (running) {
                    if (gain != appliedGain) {
                        appliedGain = gain
                        output.setVolume(appliedGain)
                    }
                    if (flushRequested) {
                        flushRequested = false
                        incoming.clear()
                        decoded.clear()
                        codec.flush()
                    }
                    decode(codec)
                    playNext(output)
                    if (System.nanoTime() - lastReport > REPORT_EVERY_NS) report()
                }
                report()
            } catch (e: Exception) {
                Log.e(TAG, "Riproduzione audio interrotta", e)
            } finally {
                runCatching { decoder?.stop() }
                decoder?.release()
                runCatching { track?.stop() }
                track?.release()
                synchronized(this@AudioPlayer) { if (playback === this) playback = null }
            }
        }

        private fun createTrack(): AudioTrack {
            val format = AudioFormat.Builder()
                .setSampleRate(RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build()
            val minimum = AudioTrack.getMinBufferSize(RATE, format.channelMask, format.encoding)
            return AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minimum, RATE * FRAME_BYTES * BUFFER_MS / 1000))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }

        private fun createDecoder(): MediaCodec {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(codecConfig))
            if (compressionType == AAC_ELD) {
                format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectELD)
            }
            return MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(format, null, null, 0)
                start()
            }
        }

        private fun decode(codec: MediaCodec) {
            while (incoming.peek() != null) {
                val index = codec.dequeueInputBuffer(0)
                if (index < 0) break
                val packet = incoming.poll() ?: break
                noteArrival(packet)
                val buffer = codec.getInputBuffer(index) ?: continue
                buffer.clear()
                buffer.put(packet.data)
                codec.queueInputBuffer(index, 0, packet.data.size, packet.captureNs / 1000, 0)
            }
            while (true) {
                val index = codec.dequeueOutputBuffer(info, 0)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    Log.i(TAG, "Audio decodificato: ${codec.outputFormat}")
                    continue
                }
                if (index < 0) break
                val buffer = codec.getOutputBuffer(index)
                if (buffer != null && info.size > 0) {
                    val pcm = ByteArray(info.size)
                    buffer.position(info.offset)
                    buffer.get(pcm)
                    decoded.addLast(Chunk(pcm, info.presentationTimeUs * 1000))
                }
                codec.releaseOutputBuffer(index, false)
            }
            while (decoded.size > MAX_DECODED) {
                decoded.removeFirst()
                skipped++
            }
        }

        private fun noteArrival(packet: Packet) {
            received++
            if (packet.captureNs < VALID_TIME_NS) return
            if (packet.arrivalNs - lagWindowStart > LAG_WINDOW_NS) {
                lagPrevious = lagCurrent
                lagCurrent = Long.MIN_VALUE
                lagWindowStart = packet.arrivalNs
            }
            lagCurrent = maxOf(lagCurrent, packet.arrivalNs - packet.captureNs)
        }

        /** Scrive un solo blocco (pacchetto o silenzio), oppure salta un pacchetto in ritardo. */
        private fun playNext(track: AudioTrack) {
            val now = clock()
            val playsAt = presentationTime(track, now)
            leadNs = playsAt - now
            updateDelay()

            val chunk = decoded.firstOrNull()
            if (chunk == null) {
                writeSilence(track, SILENCE_FRAMES)
                return
            }
            val error = playsAt - (chunk.captureNs + delayNs) // positivo: in ritardo
            if (chunk.captureNs < VALID_TIME_NS || abs(error) > UNRELIABLE_NS) {
                // orologi non ancora sincronizzati: meglio suonare subito che tacere
                decoded.removeFirst()
                write(track, chunk.pcm, chunk.pcm.size)
                played++
                return
            }
            if (error > LATE_LIMIT_NS) catchingUp = true else if (error < ON_TIME_NS) catchingUp = false
            when {
                catchingUp -> {
                    decoded.removeFirst()
                    skipped++
                }
                error < -EARLY_LIMIT_NS -> {
                    val frames = (-error * RATE / NS_PER_SECOND).coerceAtMost(SILENCE_FRAMES.toLong())
                    writeSilence(track, frames.toInt())
                }
                else -> {
                    decoded.removeFirst()
                    write(track, chunk.pcm, chunk.pcm.size)
                    played++
                    errorSumNs += error
                    errorCount++
                }
            }
        }

        /** Quando uscirà dagli altoparlanti il prossimo fotogramma che si scrive. */
        private fun presentationTime(track: AudioTrack, now: Long): Long {
            if (track.getTimestamp(stamp) && stamp.framePosition > 0) {
                val ahead = stamp.nanoTime + (written - stamp.framePosition) * NS_PER_SECOND / RATE - System.nanoTime()
                if (ahead in 0..MAX_LEAD_NS) return now + ahead
            }
            val queued = written - (track.playbackHeadPosition.toLong() and 0xFFFFFFFFL)
            return now + queued.coerceAtLeast(0) * NS_PER_SECOND / RATE + DEFAULT_OUTPUT_NS
        }

        private fun updateDelay() {
            var wanted = videoDelayNs
            val lag = maxOf(lagCurrent, lagPrevious)
            if (lag != Long.MIN_VALUE) wanted = maxOf(wanted, lag + leadNs + MARGIN_NS)
            wanted = wanted.coerceIn(0, MAX_DELAY_NS)
            // si allunga subito, si accorcia piano per non saltare pacchetti a ogni oscillazione
            delayNs = if (delayNs == 0L || wanted > delayNs) wanted else maxOf(wanted, delayNs - SHRINK_STEP_NS)
        }

        private fun writeSilence(track: AudioTrack, frames: Int) {
            if (frames <= 0) return
            write(track, silence, frames * FRAME_BYTES)
            silenceFrames += frames
        }

        /** Bloccante: è ciò che dà il ritmo al thread. */
        private fun write(track: AudioTrack, data: ByteArray, length: Int) {
            val result = track.write(data, 0, length)
            check(result >= 0) { "AudioTrack.write: errore $result" }
            written += result / FRAME_BYTES
        }

        private fun report() {
            if (received > 0) {
                val lag = maxOf(lagCurrent, lagPrevious)
                Log.i(
                    TAG,
                    "Audio: $received ricevuti, $played suonati, $skipped saltati, " +
                        "silenzio ${silenceFrames * 1000 / RATE} ms | ritardo video ${videoDelayNs / 1_000_000} ms, " +
                        "arrivo audio ${if (lag == Long.MIN_VALUE) "?" else (lag / 1_000_000).toString()} ms, " +
                        "applicato ${delayNs / 1_000_000} ms, uscita ${leadNs / 1_000_000} ms, " +
                        "scarto medio ${if (errorCount > 0) errorSumNs / errorCount / 1_000_000 else 0} ms",
                )
            }
            received = 0
            played = 0
            skipped = 0
            silenceFrames = 0
            errorSumNs = 0
            errorCount = 0
            lastReport = System.nanoTime()
        }
    }

    companion object {
        private const val TAG = "AirPlayRx"
        private const val AAC_LC = 4
        private const val AAC_ELD = 8
        private const val RATE = 44100
        private const val FRAME_BYTES = 4 // stereo a 16 bit
        private const val SILENCE_FRAMES = RATE / 100 // 10 ms
        private const val BUFFER_MS = 80
        private const val MAX_DECODED = 300 // circa 3 secondi
        private const val NS_PER_SECOND = 1_000_000_000L
        private const val VALID_TIME_NS = 1_000_000_000L * NS_PER_SECOND // prima non è un orario vero
        const val DEFAULT_VIDEO_DELAY_NS = 100_000_000L
        private const val DEFAULT_OUTPUT_NS = 40_000_000L
        private const val MAX_LEAD_NS = 1_500_000_000L
        private const val LAG_WINDOW_NS = 2 * NS_PER_SECOND
        private const val MARGIN_NS = 20_000_000L
        private const val MAX_DELAY_NS = 1_500_000_000L
        private const val SHRINK_STEP_NS = 100_000L // circa 10 ms al secondo
        private const val LATE_LIMIT_NS = 60_000_000L
        private const val ON_TIME_NS = 10_000_000L
        private const val EARLY_LIMIT_NS = 25_000_000L
        private const val UNRELIABLE_NS = 3 * NS_PER_SECOND
        private const val REPORT_EVERY_NS = 5 * NS_PER_SECOND
    }
}
