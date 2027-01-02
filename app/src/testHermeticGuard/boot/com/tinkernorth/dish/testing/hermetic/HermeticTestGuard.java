// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.testing.hermetic;

import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.URI;
import java.util.Locale;

/**
 * Bootstrap-classloader entry points invoked by bytecode injected into {@code sun.nio.ch.Net} and
 * {@code sun.nio.ch.DatagramChannelImpl}, plus the SPI DNS resolver and default {@code ProxySelector}.
 *
 * <p>All JVM unit tests must stay on loopback ({@code 127.0.0.1} / {@code ::1}): wildcard binds,
 * LAN/internet connects, UDP broadcasts, multicast joins, and external DNS lookups fail loudly.
 */
public final class HermeticTestGuard {
    private static final StackWalker STACK_WALKER = StackWalker.getInstance();

    private HermeticTestGuard() {}

    public static void checkBind(InetAddress address, int port) {
        if (address != null && address.isLoopbackAddress()) {
            return;
        }
        if ((address == null || address.isAnyLocalAddress()) && isGradleWorkerBootstrapCall()) {
            return;
        }
        if (address == null || address.isAnyLocalAddress()) {
            throw new HermeticNetworkViolationError(
                "Hermetic test guard blocked wildcard socket bind on "
                    + address
                    + ":"
                    + port
                    + "; bind explicitly to loopback (127.0.0.1 / ::1)."
            );
        }
        throw new HermeticNetworkViolationError(
            "Hermetic test guard blocked non-loopback socket bind on " + address + ":" + port + "."
        );
    }

    public static void checkConnect(InetAddress address, int port) {
        if (address != null && address.isLoopbackAddress()) {
            return;
        }
        throw new HermeticNetworkViolationError(
            "Hermetic test guard blocked non-loopback socket connect to "
                + address
                + ":"
                + port
                + "."
        );
    }

    public static void checkSend(SocketAddress target) {
        if (target == null) {
            return;
        }
        if (target instanceof InetSocketAddress isa) {
            InetAddress address = isa.getAddress();
            if (address != null && address.isLoopbackAddress()) {
                return;
            }
            throw new HermeticNetworkViolationError(
                "Hermetic test guard blocked non-loopback UDP send to " + isa + "."
            );
        }
        throw new HermeticNetworkViolationError(
            "Hermetic test guard blocked UDP send to non-loopback target " + target + "."
        );
    }

    public static void checkSendPacket(DatagramPacket packet) {
        if (packet == null) {
            return;
        }
        InetAddress address = packet.getAddress();
        if (address == null) {
            // Connected DatagramSocket: destination was already checked in checkConnect().
            return;
        }
        if (address.isLoopbackAddress()) {
            return;
        }
        throw new HermeticNetworkViolationError(
            "Hermetic test guard blocked non-loopback UDP datagram to "
                + address
                + ":"
                + packet.getPort()
                + "."
        );
    }

    public static void checkMulticastJoin(InetAddress group) {
        throw new HermeticNetworkViolationError(
            "Hermetic test guard blocked multicast group join for " + group + "."
        );
    }

    public static void checkDnsLookup(String host) {
        throw new HermeticNetworkViolationError(
            "Hermetic test guard blocked external DNS lookup for host: " + host
        );
    }

    public static void checkReverseDnsLookup(String address) {
        throw new HermeticNetworkViolationError(
            "Hermetic test guard blocked reverse DNS lookup for address: " + address
        );
    }

    public static void checkProxyUri(URI uri) {
        if (uri == null) {
            return;
        }
        String host = uri.getHost();
        if (isLoopbackHostName(host)) {
            return;
        }
        throw new HermeticNetworkViolationError(
            "Hermetic test guard blocked outbound connection via ProxySelector to " + uri + "."
        );
    }

    public static boolean isLoopbackHostName(String host) {
        if (host == null || host.isEmpty()) {
            return true;
        }
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return normalized.equals("localhost")
            || normalized.equals("localhost.")
            || normalized.equals("127.0.0.1")
            || normalized.equals("::1")
            || normalized.equals("0:0:0:0:0:0:0:1");
    }

    // Gradle's test worker IPC binds/connects before and outside any JUnit test frame.
    // Any stack that has entered Dish code or a JUnit test method is never exempted.
    private static boolean isGradleWorkerBootstrapCall() {
        return STACK_WALKER.walk(frames -> {
            boolean sawGradleWorker = false;
            var it = frames.iterator();
            while (it.hasNext()) {
                String className = it.next().getClassName();
                if (className.startsWith("com.tinkernorth.dish.")
                    || className.startsWith("org.junit.")) {
                    return false;
                }
                if (className.startsWith("org.gradle.")
                    || className.startsWith("worker.org.gradle.")) {
                    sawGradleWorker = true;
                }
            }
            return sawGradleWorker;
        });
    }
}
