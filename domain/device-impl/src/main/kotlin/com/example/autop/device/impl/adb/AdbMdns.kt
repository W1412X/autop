// 无线调试服务发现（mDNS，N199）。
// 搬运自 Shizuku (Apache-2.0, RikkaApps/Shizuku) manager/src/main/java/moe/shizuku/manager/adb/AdbMdns.kt，
// 改动：androidx Observer 换普通回调，其余逻辑原样。
package com.example.autop.device.impl.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.IOException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket

@RequiresApi(Build.VERSION_CODES.R)
class AdbMdns(
    context: Context,
    private val serviceType: String,
    private val onPortChanged: (Int) -> Unit,
) {
    @Volatile
    private var registered = false

    @Volatile
    private var running = false
    @Volatile
    private var stopWhenStarted = false
    private var serviceName: String? = null
    private val listener = DiscoveryListener(this)
    private val nsdManager: NsdManager = context.getSystemService(NsdManager::class.java)

    fun start() {
        if (running) return
        running = true
        stopWhenStarted = false
        if (!registered) {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    fun stop() {
        if (!running && !stopWhenStarted) return
        running = false
        stopWhenStarted = !registered
        if (registered) {
            registered = false
            nsdManager.stopServiceDiscovery(listener)
        }
    }

    private fun onDiscoveryStart() {
        // stop() 可能早于系统 started 回调；此时必须补发停止，不能留下发现监听。
        if (!running) {
            stopWhenStarted = false
            nsdManager.stopServiceDiscovery(listener)
            return
        }
        registered = true
    }

    private fun onDiscoveryStop() {
        registered = false
        stopWhenStarted = false
    }

    private fun onServiceFound(info: NsdServiceInfo) {
        if (running) nsdManager.resolveService(info, ResolveListener(this))
    }

    private fun onServiceLost(info: NsdServiceInfo) {
        if (info.serviceName == serviceName) onPortChanged(-1)
    }

    private fun onServiceResolved(resolvedService: NsdServiceInfo) {
        if (running &&
            NetworkInterface
                .getNetworkInterfaces()
                .asSequence()
                .any { networkInterface ->
                    networkInterface.inetAddresses
                        .asSequence()
                        .any { resolvedService.host?.hostAddress == it.hostAddress }
                } &&
            isPortAvailable(resolvedService.port)
        ) {
            serviceName = resolvedService.serviceName
            onPortChanged(resolvedService.port)
        }
    }

    private fun isPortAvailable(port: Int) =
        try {
            // N22x：绑定 0.0.0.0 判"端口是否有人监听"（127.0.0.1 只覆盖环回，服务只监听
            // WLAN 地址的 ROM 上会误判空闲、把真服务过滤掉）；bind 成功＝空闲＝不是真服务。
            ServerSocket().use {
                it.bind(InetSocketAddress("0.0.0.0", port), 1)
                false
            }
        } catch (e: IOException) {
            true
        }

    internal class DiscoveryListener(
        private val adbMdns: AdbMdns,
    ) : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) {
            Log.v(TAG, "onDiscoveryStarted: $serviceType")

            adbMdns.onDiscoveryStart()
        }

        override fun onStartDiscoveryFailed(
            serviceType: String,
            errorCode: Int,
        ) {
            Log.v(TAG, "onStartDiscoveryFailed: $serviceType, $errorCode")
        }

        override fun onDiscoveryStopped(serviceType: String) {
            Log.v(TAG, "onDiscoveryStopped: $serviceType")

            adbMdns.onDiscoveryStop()
        }

        override fun onStopDiscoveryFailed(
            serviceType: String,
            errorCode: Int,
        ) {
            Log.v(TAG, "onStopDiscoveryFailed: $serviceType, $errorCode")
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            Log.v(TAG, "onServiceFound: ${serviceInfo.serviceName}")

            adbMdns.onServiceFound(serviceInfo)
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            Log.v(TAG, "onServiceLost: ${serviceInfo.serviceName}")

            adbMdns.onServiceLost(serviceInfo)
        }
    }

    internal class ResolveListener(
        private val adbMdns: AdbMdns,
    ) : NsdManager.ResolveListener {
        @Deprecated("Deprecated in Java")
        override fun onResolveFailed(
            nsdServiceInfo: NsdServiceInfo,
            i: Int,
        ) {}

        override fun onServiceResolved(nsdServiceInfo: NsdServiceInfo) {
            adbMdns.onServiceResolved(nsdServiceInfo)
        }
    }

    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"
        const val TAG = "AdbMdns"
    }
}
