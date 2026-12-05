package io.github.ylzi91.fuocoariatv

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Quello che si sa del collegamento in corso. */
data class Session(
    val client: String?,
    val videoWidth: Int,
    val videoHeight: Int,
    val videoFrames: Int,
    val audioPackets: Int,
)

/** Eventi che la schermata mostra all'utente. Possono arrivare da qualunque thread. */
sealed interface ReceiverEvent {
    data object Starting : ReceiverEvent
    data class Announced(val name: String) : ReceiverEvent
    data class Failed(val detail: String) : ReceiverEvent
    data class Active(val session: Session) : ReceiverEvent
    /** C'è un'immagine a schermo, di queste dimensioni. */
    data class Picture(val width: Int, val height: Int) : ReceiverEvent
    data object Idle : ReceiverEvent
    /** Un dispositivo nuovo deve digitare questo PIN. */
    data class PinRequested(val pin: String) : ReceiverEvent
    data object PinDone : ReceiverEvent
}

/** Il ricevitore: server di UxPlay più annuncio mDNS. Vive finché l'app è aperta. */
class AirPlayReceiver(context: Context, private val onEvent: (ReceiverEvent) -> Unit) : NativeAirPlay.Listener {

    private val name = context.getString(R.string.receiver_name)
    private val identity = ReceiverIdentity(context)
    private val advertiser = MdnsAdvertiser(context)
    private val keyFile = File(context.filesDir, "airplay-pairing.pem")
    private val settings = Settings(context)
    /** Il log dettagliato di UxPlay serve solo nella versione di sviluppo. */
    private val debugLog = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    /** Senza, il Wi-Fi risparmia energia e i pacchetti arrivano a singhiozzo. */
    private val wifiLock = context.applicationContext.getSystemService(WifiManager::class.java)
        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "airplay-stream")
        .apply { setReferenceCounted(false) }
    private val video = VideoDecoder(
        onPicture = { width, height -> onEvent(ReceiverEvent.Picture(width, height)) },
        onStopped = { if (port != 0) onEvent(ReceiverEvent.Idle) },
    )
    private val audio = AudioPlayer(context, NativeAirPlay::localTimeNs)

    /** Diverso da zero mentre il server è attivo; lo scrive solo il thread di controllo. */
    @Volatile private var port = 0

    // usati solo sul thread di controllo
    private var address: String? = null
    private var networkWasLost = false
    private var watchdog: ScheduledFuture<*>? = null
    private var reportedFrames = 0
    private var reportedPackets = 0
    private var ticks = 0

    // aggiornati dai thread di UxPlay
    private val connections = AtomicInteger()
    private val videoFrames = AtomicInteger()
    private val videoBytes = AtomicInteger()
    private val audioPackets = AtomicInteger()
    @Volatile private var lastFeedback = 0L
    @Volatile private var client: String? = null
    @Volatile private var videoWidth = 0
    @Volatile private var videoHeight = 0
    @Volatile private var videoLagNs = 0L // media del ritardo di arrivo dei fotogrammi

    fun start() = onControlThread { startServer() }

    fun stop() = onControlThread { stopServer() }

    /** L'indirizzo della Fire TV, o null se la rete è caduta. Se torna o cambia, si riparte da capo. */
    fun networkAddress(current: String?) = onControlThread {
        if (current == null) {
            networkWasLost = true
            return@onControlThread
        }
        val changed = networkWasLost || (address != null && address != current)
        address = current
        networkWasLost = false
        if (changed && port != 0) {
            Log.i(TAG, "Rete tornata o cambiata: riavvio il ricevitore")
            stopServer()
            startServer()
        }
    }

    /** Attiva o disattiva la richiesta del PIN: il ricevitore riparte per annunciarlo. */
    fun setRequirePin(required: Boolean) = onControlThread {
        settings.requirePin = required
        if (port != 0) {
            stopServer()
            startServer()
        }
    }

    /** La Surface su cui disegnare il video; null quando sta per essere distrutta. */
    fun setSurface(surface: Surface?) = video.setSurface(surface)

    /** Quando la schermata viene distrutta. */
    fun release() {
        stop()
        video.shutdown()
    }

    // ---------- thread di controllo ----------

    private fun onControlThread(block: () -> Unit) {
        control.execute {
            runCatching(block).onFailure { Log.e(TAG, "Errore del ricevitore", it) }
        }
    }

    private fun startServer() {
        if (port != 0) return
        onEvent(ReceiverEvent.Starting)
        val result = NativeAirPlay.start(
            name.toByteArray(),
            identity.hardwareAddress,
            keyFile.path,
            this,
            debugLog,
            settings.requirePin,
        )
        if (result <= 0) {
            onEvent(ReceiverEvent.Failed("server, errore $result"))
            return
        }
        port = result
        wifiLock.acquire()
        Log.i(TAG, "Server AirPlay in ascolto sulla porta $port")
        resetSession()
        connections.set(0)
        advertise()
        watchdog = control.scheduleWithFixedDelay({ runCatching { tick() } }, 1, 1, TimeUnit.SECONDS)
    }

    private fun stopServer() {
        if (port == 0) return
        watchdog?.cancel(false)
        advertiser.stop()
        NativeAirPlay.stop()
        port = 0
        if (wifiLock.isHeld) wifiLock.release()
        stopMedia()
        Log.i(TAG, "Server AirPlay fermato")
    }

    private fun advertise() {
        val records = listOf(
            ServiceRecord("_airplay._tcp", name, port, parseTxt(NativeAirPlay.txtRecord(false))),
            ServiceRecord(
                "_raop._tcp",
                identity.hardwareAddress.toHex().uppercase() + "@" + name,
                port,
                parseTxt(NativeAirPlay.txtRecord(true)),
            ),
        )
        val registered = mutableMapOf<String, String>() // tipo -> nome effettivo
        advertiser.start(
            records,
            onRegistered = { record, actualName ->
                registered[record.type] = actualName
                if (registered.size == records.size) {
                    onEvent(ReceiverEvent.Announced(registered.getValue("_airplay._tcp")))
                }
            },
            onFailed = { record, error -> onEvent(ReceiverEvent.Failed("${record.type}, errore $error")) },
        )
    }

    /** Una volta al secondo: connessioni perse e aggiornamento dello schermo. */
    private fun tick() {
        if (port == 0) return
        if (connections.get() > 0 && SystemClock.elapsedRealtime() - lastFeedback > FEEDBACK_TIMEOUT_MS) {
            Log.w(TAG, "Nessun segnale dal dispositivo da ${FEEDBACK_TIMEOUT_MS / 1000} s: riavvio il server")
            restartServer()
            return
        }
        val frames = videoFrames.get()
        val packets = audioPackets.get()
        if (frames != reportedFrames || packets != reportedPackets) {
            reportedFrames = frames
            reportedPackets = packets
            publishSession()
            if (++ticks % 5 == 1) {
                Log.i(TAG, "Ricevuti $frames fotogrammi (${videoBytes.get() / 1024} KB) e $packets pacchetti audio")
            }
        }
    }

    private fun restartServer() {
        if (port == 0) return
        val newPort = NativeAirPlay.restartServer()
        connections.set(0)
        resetSession()
        if (newPort <= 0) {
            stopServer()
            onEvent(ReceiverEvent.Failed("riavvio del server non riuscito"))
            return
        }
        if (newPort != port) {
            port = newPort
            advertiser.stop()
            advertise()
        }
        stopMedia()
    }

    private fun stopMedia() {
        audio.stop()
        video.stop()
    }

    private fun resetSession() {
        client = null
        videoWidth = 0
        videoHeight = 0
        videoLagNs = 0
        audio.videoDelayNs = AudioPlayer.DEFAULT_VIDEO_DELAY_NS
        videoFrames.set(0)
        videoBytes.set(0)
        audioPackets.set(0)
        reportedFrames = 0
        reportedPackets = 0
        ticks = 0
    }

    private fun publishSession() {
        onEvent(
            ReceiverEvent.Active(
                Session(client, videoWidth, videoHeight, videoFrames.get(), audioPackets.get()),
            ),
        )
    }

    // ---------- notifiche di UxPlay ----------

    override fun onClient(name: ByteArray, model: ByteArray) {
        client = "${String(name)} (${String(model)})"
        Log.i(TAG, "Richiesta di collegamento da $client")
        onEvent(ReceiverEvent.PinDone)
        publishSession()
    }

    override fun onConnectionOpened() {
        lastFeedback = SystemClock.elapsedRealtime()
        Log.i(TAG, "Connessione aperta, totale ${connections.incrementAndGet()}")
    }

    override fun onConnectionClosed() {
        val left = connections.updateAndGet { (it - 1).coerceAtLeast(0) }
        Log.i(TAG, "Connessione chiusa, restano $left")
        if (left == 0 && client != null) {
            Log.i(TAG, "Sessione terminata: ${videoFrames.get()} fotogrammi, ${audioPackets.get()} pacchetti audio")
            resetSession()
            stopMedia()
        }
    }

    override fun onFeedback() {
        lastFeedback = SystemClock.elapsedRealtime()
    }

    override fun onConnectionLost(reason: Int) {
        Log.w(TAG, "Connessione persa (motivo $reason): riavvio il server")
        onControlThread { restartServer() }
    }

    override fun onMirrorRunning(running: Boolean) {
        Log.i(TAG, "Duplicazione ${if (running) "avviata" else "ferma"}")
    }

    override fun onVideoReset(type: Int) {
        Log.i(TAG, "Reset del video, tipo $type")
        if (type != NativeAirPlay.RESET_MIRRORING_STOPPED && type != NativeAirPlay.RESET_NOHOLD) return
        stopMedia()
        if (type != NativeAirPlay.RESET_MIRRORING_STOPPED) return
        // come uxplay.cpp: finita la duplicazione si chiudono le connessioni rimaste
        control.schedule({ if (port != 0) NativeAirPlay.disconnectClients() }, 200, TimeUnit.MILLISECONDS)
    }

    override fun onVideoFormat(h265: Boolean, sourceWidth: Int, sourceHeight: Int, width: Int, height: Int) {
        videoWidth = sourceWidth
        videoHeight = sourceHeight
        video.setSizeHint(sourceWidth, sourceHeight)
    }

    override fun onVideoData(data: ByteArray, localTimeNs: Long) {
        measureVideoDelay(localTimeNs)
        videoBytes.addAndGet(data.size)
        if (videoFrames.incrementAndGet() == 1) {
            Log.i(TAG, "Primo fotogramma video: ${data.size} byte, inizio ${data.copyOf(minOf(8, data.size)).toHex(" ")}")
        }
        video.submit(data)
    }

    override fun onVideoPaused(paused: Boolean) {
        Log.d(TAG, "Video ${if (paused) "in pausa" else "ripreso"}")
    }

    override fun onAudioFormat(compressionType: Int, samplesPerFrame: Int, usingScreen: Boolean) {
        Log.i(TAG, "Audio: tipo $compressionType, $samplesPerFrame campioni per pacchetto, duplicazione=$usingScreen")
        audio.start(compressionType)
    }

    override fun onAudioData(data: ByteArray, compressionType: Int, localTimeNs: Long) {
        if (audioPackets.incrementAndGet() == 1) {
            Log.i(TAG, "Primo pacchetto audio: tipo $compressionType, ${data.size} byte")
        }
        audio.submit(data, localTimeNs)
    }

    override fun onAudioFlush() = audio.flush()

    override fun onVolume(db: Float) {
        Log.i(TAG, "Volume richiesto: $db dB")
        audio.setVolume(db)
    }

    override fun onShowPin(pin: String) {
        Log.i(TAG, "PIN mostrato sullo schermo")
        onEvent(ReceiverEvent.PinRequested(pin))
    }

    override fun onClientPaired(publicKey: String, name: ByteArray) {
        Log.i(TAG, "Dispositivo abbinato con il PIN")
        settings.remember(publicKey)
        onEvent(ReceiverEvent.PinDone)
    }

    override fun isClientPaired(publicKey: String): Boolean =
        settings.isPaired(publicKey).also { Log.i(TAG, "Dispositivo ${if (it) "già abbinato" else "non abbinato: serve il PIN"}") }

    /** Ritardo cattura→schermo del video: serve all'audio per stare al passo. */
    private fun measureVideoDelay(captureNs: Long) {
        if (captureNs <= 0) return
        val lag = NativeAirPlay.localTimeNs() - captureNs
        if (lag !in -500_000_000L..2_000_000_000L) return
        videoLagNs = if (videoLagNs == 0L) lag else videoLagNs + (lag - videoLagNs) / 16
        audio.videoDelayNs = videoLagNs + VIDEO_OUTPUT_NS
    }

    private companion object {
        const val TAG = "AirPlayRx"
        const val FEEDBACK_TIMEOUT_MS = 15_000L // come MISSED_FEEDBACK_LIMIT di uxplay.cpp
        const val VIDEO_OUTPUT_NS = 45_000_000L // decodifica più comparsa a schermo, stima

        /** Uno solo per tutto il processo: la libreria nativa ha stato globale. */
        val control = Executors.newSingleThreadScheduledExecutor { Thread(it, "airplay-control") }

        /** Formato DNS-SD: un byte di lunghezza seguito da "chiave=valore". */
        fun parseTxt(bytes: ByteArray): Map<String, String> {
            val entries = linkedMapOf<String, String>()
            var offset = 0
            while (offset < bytes.size) {
                val length = bytes[offset++].toInt() and 0xFF
                if (offset + length > bytes.size) break
                val entry = String(bytes, offset, length)
                entries[entry.substringBefore('=')] = entry.substringAfter('=', "")
                offset += length
            }
            return entries
        }
    }
}
