# Astronomy Engine 2.1.19

Upstream: https://github.com/cosinekitty/astronomy/tree/v2.1.19/source/kotlin

`src/main/kotlin/io/github/cosinekitty/astronomy/astronomy.kt` is the unmodified upstream Kotlin implementation from tag `v2.1.19`. Copyright Don Cross; MIT license retained in `LICENSE`. The only local integration is `build.gradle.kts`, which compiles this code as a JVM module targeting Java 17.

This replaces the Python application's Skyfield/DE421 dependency so the Android application can calculate positions without a server or runtime ephemeris download.

Source SHA-256: `b698f7564fdbd6db78fa5777778c2538b377c1506470dfaa5669c57399c81c9a`.
