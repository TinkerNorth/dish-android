// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.bench

import android.content.Intent
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Qualifier
import javax.inject.Singleton

const val EXTRA_BENCH_FIXTURE = "com.tinkernorth.dish.bench.FIXTURE"
const val EXTRA_BENCH_CONTROLLERS = "com.tinkernorth.dish.bench.CONTROLLERS"
const val EXTRA_BENCH_PCS = "com.tinkernorth.dish.bench.PCS"
const val EXTRA_BENCH_SESSION_BAR = "com.tinkernorth.dish.bench.SESSION_BAR"
const val EXTRA_BENCH_TICK_MS = "com.tinkernorth.dish.bench.TICK_MS"

const val BENCH_FIXTURE_STARTUP = "startup"
const val BENCH_FIXTURE_REALISTIC = "realistic"
const val BENCH_FIXTURE_STRESS = "stress"

/**
 * Seeds deterministic in-memory dashboard fixtures from launch-intent extras on non-release
 * builds (`debug`, `benchmark`, `nonMinifiedRelease`, `benchmarkRelease`). Production `release`
 * builds do not compile `src/benchFixtures/java` and therefore resolve to [NoOpBenchFixtureSeeder]
 * via Dagger's `@BindsOptionalOf` with zero fixture code shipped in user-facing APKs.
 */
interface BenchFixtureSeeder {
    /** Applies any benchmark fixture encoded in [intent], returning true when a fixture ran. */
    fun applyFromIntentIfPresent(intent: Intent?): Boolean
}

/** One-line no-op fallback used in `release` builds where `src/benchFixtures/java` is absent. */
@Singleton
class NoOpBenchFixtureSeeder
    @Inject
    constructor() : BenchFixtureSeeder {
        override fun applyFromIntentIfPresent(intent: Intent?): Boolean = false
    }

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ActiveBenchFixture

@Module
@InstallIn(SingletonComponent::class)
abstract class BenchFixtureOptionalModule {
    @BindsOptionalOf
    @ActiveBenchFixture
    abstract fun optionalActiveBenchFixtureSeeder(): BenchFixtureSeeder
}

@Module
@InstallIn(SingletonComponent::class)
object BenchFixtureProvideModule {
    @Provides
    @Singleton
    fun provideBenchFixtureSeeder(
        @ActiveBenchFixture active: Optional<BenchFixtureSeeder>,
        noOp: Provider<NoOpBenchFixtureSeeder>,
    ): BenchFixtureSeeder = active.orElseGet(noOp::get)
}
