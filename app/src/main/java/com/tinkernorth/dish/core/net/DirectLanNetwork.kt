// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.net.URL
import java.net.URLConnection
import javax.net.ssl.HandshakeCompletedListener
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Single owner for opening direct LAN connections (Satellite HTTPS, Moonlight HTTP/HTTPS, and
 * Moonlight RTSP) with [Proxy.NO_PROXY] so a system HTTP or SOCKS proxy never hijacks local PC
 * traffic. Internet gateways (`HttpsControllerDbGateway`, `UpdateManifestGateway`) intentionally
 * stay on the system proxy.
 */
internal fun openDirectLanConnection(url: URL): URLConnection = url.openConnection(Proxy.NO_PROXY)

internal fun openDirectLanSocket(): Socket = Socket(Proxy.NO_PROXY)

/**
 * Wraps [delegate] so every TLS socket it creates — including unconnected sockets dialed by
 * `HttpsURLConnection` — connects over a [Proxy.NO_PROXY] TCP socket instead of inheriting the
 * default SOCKS [java.net.ProxySelector].
 */
internal fun directLanSslSocketFactory(delegate: SSLSocketFactory): SSLSocketFactory = DirectLanSslSocketFactory(delegate)

private class DirectLanSslSocketFactory(
    private val delegate: SSLSocketFactory,
) : SSLSocketFactory() {
    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(): Socket = DirectConnectingSslSocket(delegate)

    override fun createSocket(
        s: Socket,
        host: String,
        port: Int,
        autoClose: Boolean,
    ): Socket = delegate.createSocket(s, host, port, autoClose)

    override fun createSocket(
        host: String,
        port: Int,
    ): Socket = connectDirectTls(delegate, InetSocketAddress(host, port), host, port, local = null)

    override fun createSocket(
        host: String,
        port: Int,
        localHost: InetAddress,
        localPort: Int,
    ): Socket = connectDirectTls(delegate, InetSocketAddress(host, port), host, port, InetSocketAddress(localHost, localPort))

    override fun createSocket(
        host: InetAddress,
        port: Int,
    ): Socket = connectDirectTls(delegate, InetSocketAddress(host, port), host.hostAddress.orEmpty(), port, local = null)

    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int,
    ): Socket =
        connectDirectTls(
            delegate,
            InetSocketAddress(address, port),
            address.hostAddress.orEmpty(),
            port,
            InetSocketAddress(localAddress, localPort),
        )
}

private fun connectDirectTls(
    delegate: SSLSocketFactory,
    remote: InetSocketAddress,
    host: String,
    port: Int,
    local: InetSocketAddress?,
): SSLSocket {
    val raw = openDirectLanSocket()
    return try {
        if (local != null) raw.bind(local)
        raw.connect(remote)
        delegate.createSocket(raw, host, port, true) as SSLSocket
    } catch (e: IOException) {
        raw.close()
        throw e
    }
}

private class DirectConnectingSslSocket(
    private val delegate: SSLSocketFactory,
) : SSLSocket() {
    @Volatile private var inner: SSLSocket? = null

    @Volatile private var closed = false
    private var pendingSoTimeoutMs: Int? = null
    private var pendingProtocols: Array<String>? = null
    private var pendingCiphers: Array<String>? = null
    private var pendingClientMode: Boolean? = null
    private var pendingSslParameters: SSLParameters? = null
    private val pendingListeners = mutableListOf<HandshakeCompletedListener>()

    private val active: SSLSocket
        get() = inner ?: throw SocketException("Direct LAN SSL socket is not connected")

    override fun connect(endpoint: SocketAddress) = connect(endpoint, 0)

    override fun connect(
        endpoint: SocketAddress,
        timeout: Int,
    ) {
        if (closed) throw SocketException("Socket is closed")
        val inet = endpoint as? InetSocketAddress ?: throw IllegalArgumentException("Expected InetSocketAddress")
        val raw = openDirectLanSocket()
        val tls =
            try {
                pendingSoTimeoutMs?.let { raw.soTimeout = it }
                raw.connect(inet, timeout)
                val upgraded = delegate.createSocket(raw, inet.hostString, inet.port, true) as SSLSocket
                pendingSoTimeoutMs?.let { upgraded.soTimeout = it }
                pendingProtocols?.let { upgraded.enabledProtocols = it }
                pendingCiphers?.let { upgraded.enabledCipherSuites = it }
                pendingClientMode?.let { upgraded.useClientMode = it }
                pendingSslParameters?.let { upgraded.sslParameters = it }
                pendingListeners.forEach(upgraded::addHandshakeCompletedListener)
                upgraded
            } catch (e: IOException) {
                raw.close()
                throw e
            }
        inner = tls
        if (closed) tls.close()
    }

    override fun getInputStream(): InputStream = active.inputStream

    override fun getOutputStream(): OutputStream = active.outputStream

    override fun setSoTimeout(timeout: Int) {
        pendingSoTimeoutMs = timeout
        inner?.soTimeout = timeout
    }

    override fun close() {
        closed = true
        inner?.close()
    }

    override fun isClosed(): Boolean = closed || inner?.isClosed == true

    override fun isConnected(): Boolean = inner?.isConnected == true

    override fun getSSLParameters(): SSLParameters = inner?.sslParameters ?: pendingSslParameters ?: SSLParameters()

    override fun setSSLParameters(params: SSLParameters) {
        pendingSslParameters = params
        inner?.sslParameters = params
    }

    override fun getSupportedCipherSuites(): Array<String> = inner?.supportedCipherSuites ?: delegate.supportedCipherSuites

    override fun getEnabledCipherSuites(): Array<String> = inner?.enabledCipherSuites ?: pendingCiphers ?: delegate.defaultCipherSuites

    override fun setEnabledCipherSuites(suites: Array<String>) {
        pendingCiphers = suites
        inner?.enabledCipherSuites = suites
    }

    override fun getSupportedProtocols(): Array<String> = inner?.supportedProtocols ?: emptyArray()

    override fun getEnabledProtocols(): Array<String> = inner?.enabledProtocols ?: pendingProtocols ?: emptyArray()

    override fun setEnabledProtocols(protocols: Array<String>) {
        pendingProtocols = protocols
        inner?.enabledProtocols = protocols
    }

    override fun getSession(): SSLSession = active.session

    override fun addHandshakeCompletedListener(listener: HandshakeCompletedListener) {
        pendingListeners += listener
        inner?.addHandshakeCompletedListener(listener)
    }

    override fun removeHandshakeCompletedListener(listener: HandshakeCompletedListener) {
        pendingListeners -= listener
        inner?.removeHandshakeCompletedListener(listener)
    }

    override fun startHandshake() = active.startHandshake()

    override fun setUseClientMode(mode: Boolean) {
        pendingClientMode = mode
        inner?.useClientMode = mode
    }

    override fun getUseClientMode(): Boolean = inner?.useClientMode ?: pendingClientMode ?: true

    override fun setNeedClientAuth(need: Boolean) {
        inner?.needClientAuth = need
    }

    override fun getNeedClientAuth(): Boolean = inner?.needClientAuth ?: false

    override fun setWantClientAuth(want: Boolean) {
        inner?.wantClientAuth = want
    }

    override fun getWantClientAuth(): Boolean = inner?.wantClientAuth ?: false

    override fun setEnableSessionCreation(flag: Boolean) {
        inner?.enableSessionCreation = flag
    }

    override fun getEnableSessionCreation(): Boolean = inner?.enableSessionCreation ?: true
}
