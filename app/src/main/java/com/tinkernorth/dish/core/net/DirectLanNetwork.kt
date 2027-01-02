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
internal fun directLanSslSocketFactory(
    delegate: SSLSocketFactory,
    rawSocketFactory: () -> Socket = ::openDirectLanSocket,
): SSLSocketFactory = DirectLanSslSocketFactory(delegate, rawSocketFactory)

private class DirectLanSslSocketFactory(
    private val delegate: SSLSocketFactory,
    private val rawSocketFactory: () -> Socket,
) : SSLSocketFactory() {
    private val probedProtocols: Pair<Array<String>, Array<String>> by lazy {
        probeDelegateProtocols(delegate)
    }

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(): Socket {
        val (supported, enabled) = probedProtocols
        return DirectConnectingSslSocket(
            delegate = delegate,
            rawSocketFactory = rawSocketFactory,
            defaultSupportedProtocols = supported,
            defaultEnabledProtocols = enabled,
        )
    }

    override fun createSocket(
        s: Socket,
        host: String,
        port: Int,
        autoClose: Boolean,
    ): Socket = delegate.createSocket(s, host, port, autoClose)

    override fun createSocket(
        host: String,
        port: Int,
    ): Socket = connectDirectTls(delegate, rawSocketFactory, InetSocketAddress(host, port), host, port, local = null)

    override fun createSocket(
        host: String,
        port: Int,
        localHost: InetAddress,
        localPort: Int,
    ): Socket =
        connectDirectTls(
            delegate,
            rawSocketFactory,
            InetSocketAddress(host, port),
            host,
            port,
            InetSocketAddress(localHost, localPort),
        )

    override fun createSocket(
        host: InetAddress,
        port: Int,
    ): Socket =
        connectDirectTls(
            delegate,
            rawSocketFactory,
            InetSocketAddress(host, port),
            host.hostAddress.orEmpty(),
            port,
            local = null,
        )

    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int,
    ): Socket =
        connectDirectTls(
            delegate,
            rawSocketFactory,
            InetSocketAddress(address, port),
            address.hostAddress.orEmpty(),
            port,
            InetSocketAddress(localAddress, localPort),
        )
}

private fun connectDirectTls(
    delegate: SSLSocketFactory,
    rawSocketFactory: () -> Socket,
    remote: InetSocketAddress,
    host: String,
    port: Int,
    local: InetSocketAddress?,
): SSLSocket {
    val raw = rawSocketFactory()
    var succeeded = false
    try {
        if (local != null) raw.bind(local)
        raw.connect(remote)
        val upgraded = delegate.createSocket(raw, host, port, true) as SSLSocket
        succeeded = true
        return upgraded
    } finally {
        if (!succeeded) closeQuietly(raw)
    }
}

private fun probeDelegateProtocols(delegate: SSLSocketFactory): Pair<Array<String>, Array<String>> {
    val template = runCatching { delegate.createSocket() as? SSLSocket }.getOrNull() ?: return emptyArray<String>() to emptyArray()
    return try {
        template.supportedProtocols to template.enabledProtocols
    } finally {
        closeQuietly(template)
    }
}

private fun closeQuietly(socket: Socket) {
    try {
        socket.close()
    } catch (_: IOException) {
        // Best-effort cleanup after connect abort or failure.
    }
}

private sealed interface SslConfigOp {
    fun applyTo(socket: SSLSocket)

    class Protocols(
        private val values: Array<String>,
    ) : SslConfigOp {
        override fun applyTo(socket: SSLSocket) {
            socket.enabledProtocols = values.copyOf()
        }
    }

    class Ciphers(
        private val values: Array<String>,
    ) : SslConfigOp {
        override fun applyTo(socket: SSLSocket) {
            socket.enabledCipherSuites = values.copyOf()
        }
    }

    class Parameters(
        private val value: SSLParameters,
    ) : SslConfigOp {
        override fun applyTo(socket: SSLSocket) {
            socket.sslParameters = value
        }
    }

    class ClientMode(
        private val value: Boolean,
    ) : SslConfigOp {
        override fun applyTo(socket: SSLSocket) {
            socket.useClientMode = value
        }
    }

    class NeedClientAuth(
        private val value: Boolean,
    ) : SslConfigOp {
        override fun applyTo(socket: SSLSocket) {
            socket.needClientAuth = value
        }
    }

    class WantClientAuth(
        private val value: Boolean,
    ) : SslConfigOp {
        override fun applyTo(socket: SSLSocket) {
            socket.wantClientAuth = value
        }
    }

    class SessionCreation(
        private val value: Boolean,
    ) : SslConfigOp {
        override fun applyTo(socket: SSLSocket) {
            socket.enableSessionCreation = value
        }
    }
}

private abstract class DelegatingSocket : SSLSocket() {
    protected val stateLock = Any()

    @Volatile protected var inner: SSLSocket? = null

    @Volatile protected var connectingRaw: Socket? = null

    protected var pendingSoTimeoutMs: Int? = null
    protected var pendingTcpNoDelay: Boolean? = null
    protected var pendingKeepAlive: Boolean? = null

    protected val active: SSLSocket
        get() = inner ?: throw SocketException("Direct LAN SSL socket is not connected")

    override fun getInputStream(): InputStream = active.inputStream

    override fun getOutputStream(): OutputStream = active.outputStream

    override fun getInetAddress(): InetAddress? = inner?.inetAddress

    override fun getPort(): Int = inner?.port ?: 0

    override fun getLocalAddress(): InetAddress = inner?.localAddress ?: InetSocketAddress(0).address

    override fun getLocalPort(): Int = inner?.localPort ?: -1

    override fun getLocalSocketAddress(): SocketAddress? = inner?.localSocketAddress

    override fun getRemoteSocketAddress(): SocketAddress? = inner?.remoteSocketAddress

    override fun setSoTimeout(timeout: Int) {
        val target =
            synchronized(stateLock) {
                pendingSoTimeoutMs = timeout
                inner ?: connectingRaw
            }
        target?.soTimeout = timeout
    }

    override fun getSoTimeout(): Int = inner?.soTimeout ?: synchronized(stateLock) { pendingSoTimeoutMs ?: 0 }

    override fun setTcpNoDelay(on: Boolean) {
        val target =
            synchronized(stateLock) {
                pendingTcpNoDelay = on
                inner ?: connectingRaw
            }
        target?.tcpNoDelay = on
    }

    override fun getTcpNoDelay(): Boolean = inner?.tcpNoDelay ?: synchronized(stateLock) { pendingTcpNoDelay ?: false }

    override fun setKeepAlive(on: Boolean) {
        val target =
            synchronized(stateLock) {
                pendingKeepAlive = on
                inner ?: connectingRaw
            }
        target?.keepAlive = on
    }

    override fun getKeepAlive(): Boolean = inner?.keepAlive ?: synchronized(stateLock) { pendingKeepAlive ?: false }

    override fun shutdownInput() = active.shutdownInput()

    override fun shutdownOutput() = active.shutdownOutput()

    override fun isInputShutdown(): Boolean = inner?.isInputShutdown == true

    override fun isOutputShutdown(): Boolean = inner?.isOutputShutdown == true

    override fun isBound(): Boolean = inner?.isBound == true

    protected fun applyPendingSocketOptions(target: Socket) {
        pendingSoTimeoutMs?.let { target.soTimeout = it }
        pendingTcpNoDelay?.let { target.tcpNoDelay = it }
        pendingKeepAlive?.let { target.keepAlive = it }
    }
}

private class DirectConnectingSslSocket(
    private val delegate: SSLSocketFactory,
    private val rawSocketFactory: () -> Socket,
    private val defaultSupportedProtocols: Array<String>,
    private val defaultEnabledProtocols: Array<String>,
) : DelegatingSocket() {
    @Volatile private var closed = false
    private var lastProtocols: Array<String>? = null
    private var lastCiphers: Array<String>? = null
    private var lastClientMode: Boolean? = null
    private var lastNeedClientAuth: Boolean? = null
    private var lastWantClientAuth: Boolean? = null
    private var lastSessionCreation: Boolean? = null
    private var lastSslParameters: SSLParameters? = null
    private val pendingSslOps = mutableListOf<SslConfigOp>()
    private val pendingListeners = mutableListOf<HandshakeCompletedListener>()

    override fun connect(endpoint: SocketAddress) = connect(endpoint, 0)

    override fun connect(
        endpoint: SocketAddress,
        timeout: Int,
    ) {
        val inet = endpoint as? InetSocketAddress ?: throw IllegalArgumentException("Expected InetSocketAddress")
        val raw = rawSocketFactory()
        var registered = false
        var completed = false
        try {
            synchronized(stateLock) {
                if (closed) throw SocketException("Socket is closed")
                connectingRaw = raw
                registered = true
                applyPendingSocketOptions(raw)
            }
            raw.connect(inet, timeout)
            val upgraded = delegate.createSocket(raw, inet.hostString, inet.port, true) as SSLSocket
            completed = finalizeUpgrade(upgraded)
            registered = false
            if (!completed) {
                closeQuietly(upgraded)
                throw SocketException("Socket is closed")
            }
        } finally {
            if (!completed) {
                if (registered) {
                    synchronized(stateLock) {
                        if (connectingRaw === raw) connectingRaw = null
                    }
                }
                closeQuietly(raw)
            }
        }
    }

    private fun finalizeUpgrade(upgraded: SSLSocket): Boolean =
        synchronized(stateLock) {
            connectingRaw = null
            if (closed) return false
            applyPendingSocketOptions(upgraded)
            for (op in pendingSslOps) op.applyTo(upgraded)
            pendingSslOps.clear()
            for (listener in pendingListeners) upgraded.addHandshakeCompletedListener(listener)
            pendingListeners.clear()
            inner = upgraded
            true
        }

    override fun close() {
        val rawToClose: Socket?
        val tlsToClose: SSLSocket?
        synchronized(stateLock) {
            closed = true
            rawToClose = connectingRaw
            connectingRaw = null
            tlsToClose = inner
        }
        if (rawToClose != null) closeQuietly(rawToClose)
        tlsToClose?.close()
    }

    override fun isClosed(): Boolean = closed || inner?.isClosed == true

    override fun isConnected(): Boolean = inner?.isConnected == true

    override fun getSSLParameters(): SSLParameters =
        inner?.sslParameters ?: synchronized(stateLock) { lastSslParameters ?: SSLParameters() }

    override fun setSSLParameters(params: SSLParameters) {
        val live =
            synchronized(stateLock) {
                lastSslParameters = params
                params.protocols?.let { lastProtocols = it.copyOf() }
                params.cipherSuites?.let { lastCiphers = it.copyOf() }
                inner ?: run {
                    pendingSslOps += SslConfigOp.Parameters(params)
                    null
                }
            }
        live?.sslParameters = params
    }

    override fun getSupportedCipherSuites(): Array<String> = inner?.supportedCipherSuites ?: delegate.supportedCipherSuites

    override fun getEnabledCipherSuites(): Array<String> =
        inner?.enabledCipherSuites ?: synchronized(stateLock) { lastCiphers?.copyOf() ?: delegate.defaultCipherSuites }

    override fun setEnabledCipherSuites(suites: Array<String>) {
        val copy = suites.copyOf()
        val live =
            synchronized(stateLock) {
                lastCiphers = copy
                inner ?: run {
                    pendingSslOps += SslConfigOp.Ciphers(copy)
                    null
                }
            }
        live?.enabledCipherSuites = copy
    }

    override fun getSupportedProtocols(): Array<String> = inner?.supportedProtocols ?: defaultSupportedProtocols.copyOf()

    override fun getEnabledProtocols(): Array<String> =
        inner?.enabledProtocols ?: synchronized(stateLock) { lastProtocols?.copyOf() ?: defaultEnabledProtocols.copyOf() }

    override fun setEnabledProtocols(protocols: Array<String>) {
        val copy = protocols.copyOf()
        val live =
            synchronized(stateLock) {
                lastProtocols = copy
                inner ?: run {
                    pendingSslOps += SslConfigOp.Protocols(copy)
                    null
                }
            }
        live?.enabledProtocols = copy
    }

    override fun getSession(): SSLSession = active.session

    override fun addHandshakeCompletedListener(listener: HandshakeCompletedListener) {
        val live =
            synchronized(stateLock) {
                inner ?: run {
                    pendingListeners += listener
                    null
                }
            }
        live?.addHandshakeCompletedListener(listener)
    }

    override fun removeHandshakeCompletedListener(listener: HandshakeCompletedListener) {
        val live =
            synchronized(stateLock) {
                pendingListeners -= listener
                inner
            }
        live?.removeHandshakeCompletedListener(listener)
    }

    override fun startHandshake() = active.startHandshake()

    override fun setUseClientMode(mode: Boolean) {
        val live =
            synchronized(stateLock) {
                lastClientMode = mode
                inner ?: run {
                    pendingSslOps += SslConfigOp.ClientMode(mode)
                    null
                }
            }
        live?.useClientMode = mode
    }

    override fun getUseClientMode(): Boolean = inner?.useClientMode ?: synchronized(stateLock) { lastClientMode ?: true }

    override fun setNeedClientAuth(need: Boolean) {
        val live =
            synchronized(stateLock) {
                lastNeedClientAuth = need
                inner ?: run {
                    pendingSslOps += SslConfigOp.NeedClientAuth(need)
                    null
                }
            }
        live?.needClientAuth = need
    }

    override fun getNeedClientAuth(): Boolean = inner?.needClientAuth ?: synchronized(stateLock) { lastNeedClientAuth ?: false }

    override fun setWantClientAuth(want: Boolean) {
        val live =
            synchronized(stateLock) {
                lastWantClientAuth = want
                inner ?: run {
                    pendingSslOps += SslConfigOp.WantClientAuth(want)
                    null
                }
            }
        live?.wantClientAuth = want
    }

    override fun getWantClientAuth(): Boolean = inner?.wantClientAuth ?: synchronized(stateLock) { lastWantClientAuth ?: false }

    override fun setEnableSessionCreation(flag: Boolean) {
        val live =
            synchronized(stateLock) {
                lastSessionCreation = flag
                inner ?: run {
                    pendingSslOps += SslConfigOp.SessionCreation(flag)
                    null
                }
            }
        live?.enableSessionCreation = flag
    }

    override fun getEnableSessionCreation(): Boolean =
        inner?.enableSessionCreation ?: synchronized(stateLock) { lastSessionCreation ?: true }
}
