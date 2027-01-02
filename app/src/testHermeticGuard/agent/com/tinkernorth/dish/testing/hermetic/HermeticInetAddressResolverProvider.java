// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.testing.hermetic;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * JEP 418 {@link InetAddressResolverProvider} installed on JVM unit-test workers.
 *
 * <p>Numeric IP literals are parsed inside {@link InetAddress} without invoking this SPI, so
 * value-object tests keep working. {@code localhost} and the local machine hostname resolve to
 * loopback without touching OS DNS/mDNS; every other hostname or non-loopback reverse lookup
 * throws {@link HermeticNetworkViolationError}.
 */
public final class HermeticInetAddressResolverProvider extends InetAddressResolverProvider {
    @Override
    public InetAddressResolver get(Configuration configuration) {
        String localHostName = configuration.lookupLocalHostName();
        return new HermeticResolver(localHostName);
    }

    @Override
    public String name() {
        return "Dish Hermetic Test InetAddressResolver";
    }

    private static final class HermeticResolver implements InetAddressResolver {
        private static final byte[] LOOPBACK_V4 = new byte[] {127, 0, 0, 1};
        private static final byte[] LOOPBACK_V6 =
            new byte[] {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1};

        private final String localHostName;

        HermeticResolver(String localHostName) {
            this.localHostName = localHostName == null ? "" : localHostName.trim();
        }

        @Override
        public Stream<InetAddress> lookupByName(String host, LookupPolicy lookupPolicy)
            throws UnknownHostException {
            String normalized = host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
            boolean isLocal =
                normalized.equals("localhost")
                    || normalized.equals("localhost.")
                    || (!localHostName.isEmpty() && normalized.equalsIgnoreCase(localHostName));
            if (!isLocal) {
                HermeticTestGuard.checkDnsLookup(host);
            }
            int flags = lookupPolicy.characteristics();
            boolean wantV4 = (flags & LookupPolicy.IPV4) != 0;
            boolean wantV6 = (flags & LookupPolicy.IPV6) != 0;
            boolean v6First = (flags & LookupPolicy.IPV6_FIRST) != 0;
            if (!wantV4 && !wantV6) {
                wantV4 = true;
            }
            List<InetAddress> results = new ArrayList<>(2);
            if (v6First) {
                if (wantV6) {
                    results.add(InetAddress.getByAddress(host, LOOPBACK_V6));
                }
                if (wantV4) {
                    results.add(InetAddress.getByAddress(host, LOOPBACK_V4));
                }
            } else {
                if (wantV4) {
                    results.add(InetAddress.getByAddress(host, LOOPBACK_V4));
                }
                if (wantV6) {
                    results.add(InetAddress.getByAddress(host, LOOPBACK_V6));
                }
            }
            return results.stream();
        }

        @Override
        public String lookupByAddress(byte[] addr) throws UnknownHostException {
            InetAddress address = InetAddress.getByAddress(addr);
            if (address.isLoopbackAddress()) {
                return "localhost";
            }
            HermeticTestGuard.checkReverseDnsLookup(address.getHostAddress());
            throw new UnknownHostException(address.getHostAddress());
        }
    }
}
