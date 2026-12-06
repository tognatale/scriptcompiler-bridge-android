package com.scriptcompiler.bridge.relay

import okhttp3.Dns
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

private const val UPSTREAM_TIMEOUT_SECONDS = 20L

internal class UpstreamStatus(val code: Int, val headers: Headers) : IOException("Upstream answered $code")

internal class UpstreamClient(allowAddress: (InetAddress) -> Boolean) {
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(UPSTREAM_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(UPSTREAM_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val found = Dns.SYSTEM.lookup(hostname)
                if (!found.all(allowAddress)) throw UnknownHostException("Upstream address not allowed")
                return found
            }
        })
        .addNetworkInterceptor { chain ->
            val peer = chain.connection()?.socket()?.inetAddress
            if (peer == null || !allowAddress(peer)) throw IOException("Upstream address not allowed")
            chain.proceed(chain.request())
        }
        .build()

    fun fetch(url: String, headers: Map<String, String>, range: String?): Response {
        val target = url.toHttpUrlOrNull() ?: throw IOException("Upstream URL is not http")
        val sent = Headers.Builder()
        headers.forEach { (name, value) ->
            if (value.none { (it < ' ' && it != '\t') || it == '\u007f' }) sent.addUnsafeNonAscii(name, value)
        }
        sent.set("Accept-Encoding", "identity")
        if (!range.isNullOrEmpty()) sent.set("Range", range)
        val response = client.newCall(Request.Builder().url(target).headers(sent.build()).build()).execute()
        if (!response.isSuccessful) {
            response.close()
            throw UpstreamStatus(response.code, response.headers)
        }
        return response
    }

    fun close() = client.connectionPool.evictAll()
}
