package jp.solutus.skydiveremote.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address

data class DiscoveredHost(
    val serviceName: String,
    val hostAddress: String,
    val port: Int
) {
    val endpoint: String get() = "$hostAddress:$port"
}

class BonjourDiscovery(context: Context) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    private val _hosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    val hosts: StateFlow<List<DiscoveredHost>> = _hosts.asStateFlow()

    fun start() {
        if (discoveryListener != null) return

        try {
            multicastLock = wifiManager?.createMulticastLock("skydive_mdns_lock")?.apply {
                setReferenceCounted(true)
                acquire()
            }
        } catch (_: Exception) {
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.contains("_skydive-remote._tcp")) return
                resolveServiceCompat(service)
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                _hosts.value = _hosts.value.filterNot { it.serviceName == service.serviceName }
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                stop()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                stop()
            }
        }

        discoveryListener = listener
        try {
            nsdManager.discoverServices("_skydive-remote._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
            discoveryListener = null
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveServiceCompat(service: NsdServiceInfo) {
        try {
            nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit

                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val host = resolved.host ?: return
                    if (host !is Inet4Address && host.hostAddress?.contains(':') == true) {
                        // Prefer IPv4 address on LAN for clean host:port display
                        return
                    }
                    val ip = host.hostAddress ?: return
                    val entry = DiscoveredHost(
                        serviceName = resolved.serviceName,
                        hostAddress = ip,
                        port = resolved.port
                    )
                    val updated = _hosts.value
                        .filterNot { it.endpoint == entry.endpoint || it.serviceName == entry.serviceName } + entry
                    _hosts.value = updated
                }
            })
        } catch (_: Exception) {
        }
    }

    fun stop() {
        discoveryListener?.let {
            try {
                nsdManager.stopServiceDiscovery(it)
            } catch (_: Exception) {
            }
        }
        discoveryListener = null
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
        multicastLock = null
    }
}
