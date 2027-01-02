// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.testing.hermetic;

/**
 * Thrown by the JVM unit-test hermetic guard when a test or production code under test attempts
 * a non-loopback socket bind/connect/send, multicast join, or non-local DNS lookup.
 *
 * <p>Extends {@link AssertionError} so {@code catch (IOException)} or {@code catch (Exception)}
 * inside production code cannot swallow a network leak silently.
 */
public final class HermeticNetworkViolationError extends AssertionError {
    private static final long serialVersionUID = 1L;

    public HermeticNetworkViolationError(String message) {
        super(message);
    }
}
