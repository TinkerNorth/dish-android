# Dish Android: benchmark-only R8/ProGuard keep rules.
#
# Applied ONLY to the `benchmark` build type (never `release`), so release builds
# continue dead-code stripping HotPathBenchController when HOTPATH_BENCH = false.
-keep class com.tinkernorth.dish.bench.HotPathBenchController {
    *;
}
-keep class com.tinkernorth.dish.bench.HotPathBenchController$BenchToggleReceiver {
    *;
}
