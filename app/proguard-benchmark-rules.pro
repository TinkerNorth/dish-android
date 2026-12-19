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

# Preserve benchmark fixture seeder and the private StateFlow backing fields it updates in-memory
# for live-session (DishSessionBar + DishSlotMeter) benchmark fixtures.
-keep class com.tinkernorth.dish.bench.ActiveBenchFixtureSeeder {
    *;
}
-keepclassmembers class com.tinkernorth.dish.source.connection.SatelliteConnectionManager {
    kotlinx.coroutines.flow.MutableStateFlow _connections;
}
-keepclassmembers class com.tinkernorth.dish.source.connection.SatelliteConnection {
    kotlinx.coroutines.flow.MutableStateFlow _state;
}
-keepclassmembers interface kotlinx.coroutines.flow.MutableStateFlow {
    public void setValue(java.lang.Object);
}
