// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Diagnostic only: no response bodies, full URLs, exception messages or cookies are logged. */
class AniWaveNetworkCheckTest {
    @Test(timeout = 180_000)
    fun compareJvmRequests() {
        assumeTrue("Explicit network diagnosis", System.getenv("ANIMATINEE_NETWORK_CHECK") == "1")
        for (host in listOf("aniwave.cx", "aniwave.bz")) {
            try {
                println("NETWORK host=$host dns=${InetAddress.getAllByName(host).joinToString { it.hostAddress.orEmpty() }}")
            } catch (error: IOException) {
                println("NETWORK host=$host dns_error=${error.javaClass.simpleName}")
            }
            for (http1 in listOf(false, true)) for (browser in listOf(false, true)) {
                val mode = if (http1) "http1" else "auto"
                val ua = if (browser) "browser" else "catalog"
                var phase = "start"
                val listener = object : EventListener() {
                    override fun dnsStart(call: Call, domainName: String) { phase = "dns" }
                    override fun connectStart(call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy) { phase = "connect" }
                    override fun secureConnectStart(call: Call) { phase = "tls" }
                    override fun secureConnectEnd(call: Call, handshake: Handshake?) { phase = "tls_verified" }
                    override fun requestHeadersEnd(call: Call, request: Request) { phase = "request_sent" }
                    override fun responseHeadersStart(call: Call) { phase = "response_headers" }
                }
                val builder = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).followRedirects(false).eventListener(listener)
                if (http1) builder.protocols(listOf(Protocol.HTTP_1_1))
                val client = builder.build()
                try {
                    val request = Request.Builder().url("https://$host/api-proxy/info/21?source=anilist")
                        .header("User-Agent", if (browser) ANIWAVE_BROWSER_USER_AGENT else "AniMatinee-AniWave/1.0 (CloudStream)").build()
                    val result = runBlocking {
                        client.newCall(request).readGuestBody { response ->
                            "status=${response.code} protocol=${response.protocol} tls=${response.handshake?.tlsVersion}"
                        }
                    }
                    println("NETWORK host=$host mode=$mode ua=$ua $result")
                } catch (error: IOException) {
                    val types = mutableListOf<String>()
                    fun inspect(cause: Throwable, depth: Int) {
                        if (depth > 4) return
                        types += cause.javaClass.name
                        cause.cause?.takeIf { it !== cause }?.let { inspect(it, depth + 1) }
                        cause.suppressed.take(4).forEach { inspect(it, depth + 1) }
                    }
                    inspect(error, 0)
                    println("NETWORK host=$host mode=$mode ua=$ua phase=$phase error_types=${types.distinct()}")
                } finally {
                    client.connectionPool.evictAll()
                    client.dispatcher.executorService.shutdown()
                }
            }
        }
    }
}
