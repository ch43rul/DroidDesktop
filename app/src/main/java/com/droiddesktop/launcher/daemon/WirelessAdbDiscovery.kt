package com.droiddesktop.launcher.daemon

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.InetAddress
import java.util.ArrayDeque
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Discovers Android Wireless Debugging mDNS endpoints for both pairing
 * (`_adb-tls-pairing._tcp.`) and TLS connection (`_adb-tls-connect._tcp.`).
 */
class WirelessAdbDiscovery(context: Context) {

    private val appContext: Context = context.applicationContext
    private val nsdManager: NsdManager? = appContext.getSystemService(NsdManager::class.java)
    private val wifiManager: WifiManager? = appContext.getSystemService(WifiManager::class.java)
    private val lock = Any()
    private var multicastLock: WifiManager.MulticastLock? = null

    private val callbackExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DroidDesktop-NsdCallback").apply { isDaemon = true }
    }

    private val _pairingEndpoint = MutableStateFlow<PairingEndpoint?>(null)
    val pairingEndpoint: StateFlow<PairingEndpoint?> = _pairingEndpoint.asStateFlow()

    private val _connectEndpoint = MutableStateFlow<PairingEndpoint?>(null)
    val connectEndpoint: StateFlow<PairingEndpoint?> = _connectEndpoint.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private var pairingDiscoveryListener: NsdManager.DiscoveryListener? = null
    private var connectDiscoveryListener: NsdManager.DiscoveryListener? = null
    private var pairingDiscoveryActive = false
    private var connectDiscoveryActive = false

    // API 34+ active ServiceInfoCallbacks keyed by "serviceType|serviceName".
    private val serviceInfoCallbacks = HashMap<String, Any>()

    // API 33 serialized resolve queue to avoid NsdManager.FAILURE_ALREADY_ACTIVE.
    private val pendingResolves = ArrayDeque<Pair<NsdServiceInfo, Boolean>>()
    private var resolveInFlight = false

    fun startDiscovery() {
        val manager = nsdManager ?: return
        synchronized(lock) {
            if (multicastLock?.isHeld != true) {
                runCatching {
                    val lockObj = multicastLock
                        ?: wifiManager?.createMulticastLock("droiddesktop_mdns")?.apply {
                            setReferenceCounted(false)
                        }
                    if (lockObj != null) {
                        lockObj.acquire()
                        multicastLock = lockObj
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Failed to acquire Wi-Fi MulticastLock for mDNS discovery", err)
                }
            }

            if (!pairingDiscoveryActive) {
                val listener = createDiscoveryListener(isPairing = true)
                pairingDiscoveryListener = listener
                val started = runCatching {
                    manager.discoverServices(
                        SERVICE_TYPE_PAIRING,
                        NsdManager.PROTOCOL_DNS_SD,
                        listener
                    )
                    true
                }.onFailure { err ->
                    Log.w(TAG, "Failed to start pairing mDNS discovery", err)
                }.getOrDefault(false)
                pairingDiscoveryActive = started
                if (!started) pairingDiscoveryListener = null
            }

            if (!connectDiscoveryActive) {
                val listener = createDiscoveryListener(isPairing = false)
                connectDiscoveryListener = listener
                val started = runCatching {
                    manager.discoverServices(
                        SERVICE_TYPE_CONNECT,
                        NsdManager.PROTOCOL_DNS_SD,
                        listener
                    )
                    true
                }.onFailure { err ->
                    Log.w(TAG, "Failed to start connect mDNS discovery", err)
                }.getOrDefault(false)
                connectDiscoveryActive = started
                if (!started) connectDiscoveryListener = null
            }

            _isDiscovering.value = pairingDiscoveryActive || connectDiscoveryActive
        }
    }

    fun stopDiscovery() {
        val manager = nsdManager
        synchronized(lock) {
            if (manager != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    unregisterAllServiceInfoCallbacksLocked(manager)
                }
                pairingDiscoveryListener?.let { listener ->
                    runCatching { manager.stopServiceDiscovery(listener) }
                }
                connectDiscoveryListener?.let { listener ->
                    runCatching { manager.stopServiceDiscovery(listener) }
                }
            }
            multicastLock?.let { lockObj ->
                runCatching {
                    if (lockObj.isHeld) lockObj.release()
                }.onFailure { err ->
                    Log.w(TAG, "Failed to release Wi-Fi MulticastLock", err)
                }
            }
            multicastLock = null
            pairingDiscoveryListener = null
            connectDiscoveryListener = null
            pairingDiscoveryActive = false
            connectDiscoveryActive = false
            pendingResolves.clear()
            resolveInFlight = false
            _pairingEndpoint.value = null
            _isDiscovering.value = false
        }
    }

    private fun createDiscoveryListener(isPairing: Boolean): NsdManager.DiscoveryListener {
        val expectedType = if (isPairing) SERVICE_TYPE_PAIRING else SERVICE_TYPE_CONNECT
        return object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                synchronized(lock) {
                    if (isPairing) pairingDiscoveryActive = true else connectDiscoveryActive = true
                    _isDiscovering.value = pairingDiscoveryActive || connectDiscoveryActive
                }
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                val discoveredType = serviceInfo.serviceType?.trim().orEmpty()
                if (discoveredType.isNotEmpty() && !discoveredType.contains(expectedType.trimEnd('.'))) {
                    return
                }
                val manager = nsdManager ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    registerInfoCallbackApi34(manager, serviceInfo, expectedType, isPairing)
                } else {
                    enqueueResolveApi33(serviceInfo, isPairing)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val name = serviceInfo.serviceName.orEmpty()
                synchronized(lock) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        val key = serviceKey(expectedType, name)
                        val callback = serviceInfoCallbacks.remove(key)
                        if (callback != null && nsdManager != null) {
                            unregisterCallbackApi34(nsdManager, callback)
                        }
                    }
                    if (isPairing) {
                        val current = _pairingEndpoint.value
                        if (current != null && current.serviceName == name) {
                            _pairingEndpoint.value = null
                        }
                    } else {
                        val current = _connectEndpoint.value
                        if (current != null && current.serviceName == name) {
                            _connectEndpoint.value = null
                        }
                    }
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                synchronized(lock) {
                    if (isPairing) pairingDiscoveryActive = false else connectDiscoveryActive = false
                    _isDiscovering.value = pairingDiscoveryActive || connectDiscoveryActive
                }
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "mDNS startDiscovery failed for $serviceType (code=$errorCode)")
                synchronized(lock) {
                    if (isPairing) {
                        pairingDiscoveryActive = false
                        pairingDiscoveryListener = null
                    } else {
                        connectDiscoveryActive = false
                        connectDiscoveryListener = null
                    }
                    _isDiscovering.value = pairingDiscoveryActive || connectDiscoveryActive
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "mDNS stopDiscovery failed for $serviceType (code=$errorCode)")
                synchronized(lock) {
                    if (isPairing) pairingDiscoveryActive = false else connectDiscoveryActive = false
                    _isDiscovering.value = pairingDiscoveryActive || connectDiscoveryActive
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun registerInfoCallbackApi34(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo,
        serviceType: String,
        isPairing: Boolean
    ) {
        val name = serviceInfo.serviceName.orEmpty()
        if (name.isEmpty()) return
        val key = serviceKey(serviceType, name)
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                Log.w(TAG, "ServiceInfoCallback registration failed for $key (code=$errorCode)")
                synchronized(lock) {
                    serviceInfoCallbacks.remove(key)
                }
            }

            override fun onServiceUpdated(updatedInfo: NsdServiceInfo) {
                val port = updatedInfo.port
                if (port !in 1..65535) return
                val host = pickPreferredHost(updatedInfo.hostAddresses) ?: DEFAULT_LOOPBACK_HOST
                val endpoint = PairingEndpoint(
                    host = host,
                    port = port,
                    serviceName = updatedInfo.serviceName.orEmpty()
                )
                if (isPairing) {
                    _pairingEndpoint.value = endpoint
                } else {
                    _connectEndpoint.value = endpoint
                }
            }

            override fun onServiceLost() {
                synchronized(lock) {
                    serviceInfoCallbacks.remove(key)
                    if (isPairing) {
                        if (_pairingEndpoint.value?.serviceName == name) {
                            _pairingEndpoint.value = null
                        }
                    } else {
                        if (_connectEndpoint.value?.serviceName == name) {
                            _connectEndpoint.value = null
                        }
                    }
                }
            }

            override fun onServiceInfoCallbackUnregistered() = Unit
        }

        synchronized(lock) {
            serviceInfoCallbacks.remove(key)?.let { existing ->
                unregisterCallbackApi34(manager, existing)
            }
            if (callbackExecutor.isShutdown) return
            val registered = runCatching {
                manager.registerServiceInfoCallback(serviceInfo, callbackExecutor, callback)
                true
            }.onFailure { err ->
                Log.w(TAG, "registerServiceInfoCallback failed for $key", err)
            }.getOrDefault(false)
            if (registered) {
                serviceInfoCallbacks[key] = callback
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregisterAllServiceInfoCallbacksLocked(manager: NsdManager) {
        val values = serviceInfoCallbacks.values.toList()
        serviceInfoCallbacks.clear()
        for (callback in values) {
            unregisterCallbackApi34(manager, callback)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregisterCallbackApi34(manager: NsdManager, callback: Any) {
        val typed = callback as? NsdManager.ServiceInfoCallback ?: return
        runCatching {
            manager.unregisterServiceInfoCallback(typed)
        }
    }

    private fun enqueueResolveApi33(serviceInfo: NsdServiceInfo, isPairing: Boolean) {
        synchronized(lock) {
            pendingResolves.addLast(serviceInfo to isPairing)
            if (!resolveInFlight) {
                resolveNextApi33Locked()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveNextApi33Locked() {
        val manager = nsdManager ?: run {
            pendingResolves.clear()
            resolveInFlight = false
            return
        }
        val next = pendingResolves.pollFirst() ?: run {
            resolveInFlight = false
            return
        }
        resolveInFlight = true
        val (serviceInfo, isPairing) = next
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(failedInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "resolveService failed for ${failedInfo.serviceName} (code=$errorCode)")
                synchronized(lock) {
                    resolveInFlight = false
                    resolveNextApi33Locked()
                }
            }

            override fun onServiceResolved(resolvedInfo: NsdServiceInfo) {
                val port = resolvedInfo.port
                if (port in 1..65535) {
                    val host = resolvedInfo.host?.let { pickPreferredHost(listOf(it)) }
                        ?: DEFAULT_LOOPBACK_HOST
                    val endpoint = PairingEndpoint(
                        host = host,
                        port = port,
                        serviceName = resolvedInfo.serviceName.orEmpty()
                    )
                    if (isPairing) {
                        _pairingEndpoint.value = endpoint
                    } else {
                        _connectEndpoint.value = endpoint
                    }
                }
                synchronized(lock) {
                    resolveInFlight = false
                    resolveNextApi33Locked()
                }
            }
        }

        val started = runCatching {
            manager.resolveService(serviceInfo, listener)
            true
        }.onFailure { err ->
            Log.w(TAG, "resolveService threw for ${serviceInfo.serviceName}", err)
        }.getOrDefault(false)

        if (!started) {
            resolveInFlight = false
            if (pendingResolves.isNotEmpty()) {
                resolveNextApi33Locked()
            }
        }
    }

    private fun pickPreferredHost(addresses: List<InetAddress>): String? {
        if (addresses.isEmpty()) return null
        val ipv4Addresses = addresses.filterIsInstance<Inet4Address>()
        val chosen = ipv4Addresses.firstOrNull { it.isLoopbackAddress }
            ?: ipv4Addresses.firstOrNull { it.isSiteLocalAddress }
            ?: ipv4Addresses.firstOrNull()
            ?: addresses.firstOrNull { it.isLoopbackAddress }
            ?: addresses.firstOrNull()
            ?: return null
        return chosen.hostAddress?.substringBefore('%')?.takeIf { it.isNotBlank() }
    }

    private fun serviceKey(serviceType: String, serviceName: String): String =
        "$serviceType|$serviceName"

    companion object {
        private const val TAG = "WirelessAdbDiscovery"
        const val SERVICE_TYPE_PAIRING = "_adb-tls-pairing._tcp."
        const val SERVICE_TYPE_CONNECT = "_adb-tls-connect._tcp."
        private const val DEFAULT_LOOPBACK_HOST = "127.0.0.1"
    }
}
