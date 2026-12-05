package io.github.ylzi91.fuocoariatv

import android.app.Activity
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import java.net.Inet4Address

/** Il video a schermo intero e, quando non c'è, la schermata di attesa. */
class MainActivity : Activity(), SurfaceHolder.Callback {

    private lateinit var videoView: SurfaceView
    private lateinit var framer: VideoFramer
    private lateinit var framingView: TextView
    private val hideFraming = Runnable { framingView.visibility = View.GONE }
    private lateinit var waitingView: View
    private lateinit var settings: Settings
    private lateinit var pinButton: Button
    private lateinit var pinOverlay: View
    private lateinit var pinView: TextView
    private val hidePin = Runnable { pinOverlay.visibility = View.GONE }
    private lateinit var infoButton: Button
    private lateinit var infoOverlay: View

    private lateinit var nameView: TextView
    private lateinit var statusView: TextView
    private lateinit var addressView: TextView
    private lateinit var receiver: AirPlayReceiver
    private lateinit var connectivity: ConnectivityManager

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            showAddress(linkProperties.ipv4Address())
        }

        override fun onLost(network: Network) {
            showAddress(null)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // niente salvaschermo mentre l'app è aperta, così il ricevitore resta raggiungibile
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        nameView = findViewById(R.id.name)
        statusView = findViewById(R.id.status)
        videoView = findViewById(R.id.video)
        waitingView = findViewById(R.id.waiting)
        framingView = findViewById(R.id.framing)
        framer = VideoFramer(this, videoView)
        addressView = findViewById(R.id.address)
        connectivity = getSystemService(ConnectivityManager::class.java)
        receiver = AirPlayReceiver(this) { runOnUiThread { show(it) } }
        videoView.holder.addCallback(this)
        settings = Settings(this)
        pinOverlay = findViewById(R.id.pin_overlay)
        pinView = findViewById(R.id.pin_code)
        pinButton = findViewById(R.id.pin_button)
        showPinSetting(settings.requirePin)
        pinButton.setOnClickListener {
            val required = !settings.requirePin
            showPinSetting(required)
            settings.requirePin = required
            receiver.setRequirePin(required)
        }
        infoOverlay = findViewById(R.id.info_overlay)
        infoButton = findViewById(R.id.info_button)
        findViewById<TextView>(R.id.info_version).text =
            getString(R.string.info_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        infoButton.setOnClickListener { showInfo(true) }
        // a fuoco di default, così un primo tasto centrale premuto per sbaglio
        // non disattiva il PIN invece di aprire le informazioni
        infoButton.requestFocus()
    }

    override fun onStart() {
        super.onStart()
        val current = connectivity.activeNetwork?.let { connectivity.getLinkProperties(it) }
        showAddress(current?.ipv4Address())
        connectivity.registerDefaultNetworkCallback(networkCallback)
        receiver.start()
    }

    override fun onStop() {
        framer.hide()
        receiver.stop()
        connectivity.unregisterNetworkCallback(networkCallback)
        super.onStop()
    }

    override fun onDestroy() {
        videoView.holder.removeCallback(this)
        receiver.release()
        super.onDestroy()
    }

    /** Durante la duplicazione il tasto centrale (o Menu) del telecomando cambia il formato. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val changes = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_MENU
        if (!changes || !framer.showing) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) {
            framingView.setText(
                when (framer.nextMode()) {
                    FramingMode.AUTO -> R.string.framing_auto
                    FramingMode.ORIGINAL -> R.string.framing_original
                    FramingMode.ZOOM -> R.string.framing_zoom
                },
            )
            framingView.visibility = View.VISIBLE
            framingView.removeCallbacks(hideFraming)
            framingView.postDelayed(hideFraming, 3_000)
        }
        return true
    }

    override fun surfaceCreated(holder: SurfaceHolder) = receiver.setSurface(holder.surface)

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) = receiver.setSurface(null)

    @Suppress("DEPRECATION") // l'API sostitutiva non esiste su Android 9
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        }
    }

    /** Tasto Indietro: chiude prima le Informazioni, senza uscire dall'app. */
    @Suppress("MissingSuperCall", "OVERRIDE_DEPRECATION", "DEPRECATION") // onBackPressed è ancora quello giusto su Fire OS 7
    override fun onBackPressed() {
        if (infoOverlay.visibility == View.VISIBLE) {
            showInfo(false)
            return
        }
        super.onBackPressed()
    }

    private fun showInfo(visible: Boolean) {
        infoOverlay.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) {
            pinOverlay.removeCallbacks(hidePin)
            hidePin.run()
        }
    }

    private fun showPinSetting(required: Boolean) {
        pinButton.setText(if (required) R.string.pin_setting_on else R.string.pin_setting_off)
    }

    private fun showPin(pin: String?) {
        pinOverlay.removeCallbacks(hidePin)
        if (pin == null) {
            hidePin.run()
            return
        }
        showInfo(false)
        pinView.text = pin
        pinOverlay.visibility = View.VISIBLE
        pinOverlay.postDelayed(hidePin, PIN_TIMEOUT_MS)
    }

    private fun show(event: ReceiverEvent) {
        when (event) {
            is ReceiverEvent.PinRequested -> return showPin(event.pin)
            ReceiverEvent.PinDone -> return showPin(null)
            ReceiverEvent.Starting, is ReceiverEvent.Picture -> showPin(null)
            else -> Unit
        }
        if (event is ReceiverEvent.Picture) {
            framer.show(event.width, event.height)
            waitingView.visibility = View.GONE
            return
        }
        // gli aggiornamenti dei contatori non devono coprire il video
        if (event !is ReceiverEvent.Active) {
            framer.hide()
            framingView.visibility = View.GONE
            waitingView.visibility = View.VISIBLE
        }
        statusView.text = when (event) {
            ReceiverEvent.Starting -> getString(R.string.status_starting)
            is ReceiverEvent.Announced -> {
                nameView.text = event.name
                getString(R.string.status_announced)
            }
            is ReceiverEvent.Failed -> getString(R.string.status_failed, event.detail)
            ReceiverEvent.Idle -> getString(R.string.status_announced)
            is ReceiverEvent.Active -> describe(event.session)
            is ReceiverEvent.Picture, is ReceiverEvent.PinRequested, ReceiverEvent.PinDone -> return
        }
    }

    private fun describe(session: Session): String {
        val client = session.client ?: getString(R.string.unknown_client)
        if (session.videoFrames == 0 && session.audioPackets == 0) {
            return getString(R.string.status_connecting, client)
        }
        return getString(
            R.string.status_receiving,
            client,
            session.videoWidth,
            session.videoHeight,
            session.videoFrames,
            session.audioPackets,
        )
    }

    private fun showAddress(ip: String?) = runOnUiThread {
        Log.i(TAG, "Indirizzo IP: ${ip ?: "nessuno"}")
        receiver.networkAddress(ip)
        addressView.text =
            if (ip != null) getString(R.string.address, ip) else getString(R.string.no_network)
    }

    private fun LinkProperties.ipv4Address(): String? = linkAddresses
        .map { it.address }
        .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
        ?.hostAddress

    private companion object {
        const val TAG = "AirPlayRx"
        const val PIN_TIMEOUT_MS = 90_000L
    }
}
