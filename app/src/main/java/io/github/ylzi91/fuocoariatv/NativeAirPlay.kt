package io.github.ylzi91.fuocoariatv

/**
 * Ponte JNI verso la libreria di UxPlay (src/main/cpp/jni/airplay_jni.c).
 * Le funzioni di controllo vanno chiamate sempre dallo stesso thread.
 */
object NativeAirPlay {

    init {
        System.loadLibrary("airplayrx")
    }

    /** Avvia il server e prepara i record mDNS. Restituisce la porta, o un numero negativo se fallisce. */
    external fun start(
        name: ByteArray,
        hardwareAddress: ByteArray,
        keyFile: String,
        listener: Listener,
        debugLog: Boolean,
        requirePin: Boolean,
    ): Int

    /** Record TXT di _raop._tcp (true) o _airplay._tcp (false), nel formato DNS-SD. */
    external fun txtRecord(raop: Boolean): ByteArray

    external fun disconnectClients()

    /** Ferma e riapre il server dopo una connessione persa. Restituisce la porta. */
    external fun restartServer(): Int

    external fun stop()

    /** L'orologio su cui UxPlay esprime gli orari di audio e video, in nanosecondi. Da qualunque thread. */
    external fun localTimeNs(): Long

    /** Chiamate dai thread di UxPlay: devono tornare in fretta. */
    interface Listener {
        fun onClient(name: ByteArray, model: ByteArray)
        fun onConnectionOpened()
        fun onConnectionClosed()
        fun onFeedback()
        fun onConnectionLost(reason: Int)
        fun onMirrorRunning(running: Boolean)
        fun onVideoReset(type: Int)
        fun onVideoFormat(h265: Boolean, sourceWidth: Int, sourceHeight: Int, width: Int, height: Int)
        fun onVideoData(data: ByteArray, localTimeNs: Long)
        fun onVideoPaused(paused: Boolean)
        fun onAudioFormat(compressionType: Int, samplesPerFrame: Int, usingScreen: Boolean)
        fun onAudioData(data: ByteArray, compressionType: Int, localTimeNs: Long)
        fun onAudioFlush()
        fun onVolume(db: Float)

        /** Da mostrare sullo schermo: il dispositivo che si abbina deve digitarlo. */
        fun onShowPin(pin: String)

        /** Un dispositivo ha superato il PIN: va ricordato tramite la sua chiave pubblica. */
        fun onClientPaired(publicKey: String, name: ByteArray)

        fun isClientPaired(publicKey: String): Boolean
    }

    /** Valori di reset_type_t in raop.h. */
    const val RESET_NOHOLD = 0
    const val RESET_MIRRORING_STOPPED = 1
}
