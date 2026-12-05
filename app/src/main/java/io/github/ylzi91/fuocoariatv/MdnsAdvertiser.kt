package io.github.ylzi91.fuocoariatv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log

/** Un servizio Bonjour/mDNS da pubblicare. */
data class ServiceRecord(
    val type: String,
    val name: String,
    val port: Int,
    val txt: Map<String, String>,
)

/** Pubblica i servizi con NsdManager, tenendo il MulticastLock del Wi-Fi finché sono attivi. */
class MdnsAdvertiser(context: Context) {

    private val nsd = context.getSystemService(NsdManager::class.java)
    private val multicastLock = context.applicationContext
        .getSystemService(WifiManager::class.java)
        .createMulticastLock("airplay-mdns")
        .apply { setReferenceCounted(false) }
    private val active = mutableListOf<NsdManager.RegistrationListener>()

    /**
     * [onRegistered] riceve il nome effettivo (il sistema lo cambia in caso di doppioni),
     * [onFailed] il codice di errore di NsdManager. Arrivano su un thread di sistema.
     */
    fun start(
        records: List<ServiceRecord>,
        onRegistered: (ServiceRecord, String) -> Unit,
        onFailed: (ServiceRecord, Int) -> Unit,
    ) {
        multicastLock.acquire()
        for (record in records) {
            val info = NsdServiceInfo().apply {
                serviceType = record.type
                serviceName = record.name
                port = record.port
                record.txt.forEach { (key, value) -> setAttribute(key, value) }
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(registered: NsdServiceInfo) {
                    Log.i(TAG, "mDNS registrato: \"${registered.serviceName}\" ${record.type} porta ${record.port}")
                    onRegistered(record, registered.serviceName)
                }

                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.e(TAG, "mDNS: registrazione ${record.type} fallita, errore $errorCode")
                    onFailed(record, errorCode)
                }

                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                    Log.i(TAG, "mDNS rimosso: ${record.type}")
                }

                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "mDNS: rimozione ${record.type} fallita, errore $errorCode")
                }
            }
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            active += listener
        }
    }

    fun stop() {
        for (listener in active) {
            // lancia un'eccezione se la registrazione era già fallita: non c'è nulla da rimuovere
            runCatching { nsd.unregisterService(listener) }
                .onFailure { Log.w(TAG, "mDNS: ${it.message}") }
        }
        active.clear()
        if (multicastLock.isHeld) multicastLock.release()
    }

    private companion object {
        const val TAG = "AirPlayRx"
    }
}
