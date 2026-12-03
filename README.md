# Nox Orbis for Android

A standalone, native Kotlin Android version of [Nox Orbis](https://github.com/ulyssestenn/noxorbis), the night-sky observing planner. No web server, Python installation, account, advertising, or analytics is required. Android 8.0 (API 26) and newer.

## Features

- City search, optional approximate device location, or offline manual coordinates and an IANA timezone.
- Date selection and previous/next night controls; naked eye, 10×50 binoculars, and 150 mm telescope presets.
- On-device Moon and planetary positions, sunset/sunrise, twilight, Moon phase illustration, and nightly target rankings.
- Native touch sky chart: five-minute time slider, pinch zoom, drag to pan, rotation, object selection, constellation lines, and independent layers for stars, Moon/planets, deep-sky objects, non-Messier targets, and labels. Deep-sky symbols are enabled by default.
- Equipment-specific descriptions, sourced magnitude estimates, verified Wikipedia links, and SIMBAD fallbacks from the original project.
- Continuous observing-window recommendation, hourly cloud forecasts, and explicit clear-sky assumptions when forecasts are unavailable. Intervals at or above 90% cloud cover are excluded.
- Automatic Light Pollution Atlas lookup, cached tiles, and manual sky-brightness overrides. An unavailable atlas uses a clearly labeled suburban-sky assumption.
- Search within 25, 50, or 100 straight-line miles for a darker area. Compares the local forecast and timezone separately. Includes Google Maps and light-pollution-map links.
- “Tonight’s best” and “Darker sky” lists. The second contains only newly visible targets; existing targets with improved ratings receive an “Easier at darker site” badge. List filters and text search are available.
- Red-light display mode. Settings are stored only on the device. The chart and bundled catalogs work offline; forecasts, city lookup, and new atlas tiles require internet.

## Build and run

Open the project in Android Studio, or install JDK 17 and the Android SDK (platform 35 and build tools 35.0.0), then run:

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease assembleDebugAndroidTest
```

Set `ANDROID_HOME`, or create an untracked `local.properties` containing `sdk.dir=/path/to/android-sdk`. The checked-in Gradle wrapper includes its distribution checksum. The astronomy library is vendored, so no JitPack availability is needed.

Install a development build on a connected Android device:

```sh
adb install app/build/outputs/apk/debug/app-debug.apk
```

Run the native UI smoke test on an emulator or connected device:

```sh
./gradlew connectedDebugAndroidTest
```

The GitHub Actions workflow builds debug and unsigned release variants, runs unit tests and Android lint, uploads a debug APK and reports, and runs the UI smoke test on an API 35 emulator. Download the `nox-orbis-debug-apk` artifact from a successful workflow run. Release signing credentials are deliberately not included; configure your own signing before distributing through Google Play.

## Architecture and provenance

The web project was reviewed at source revision `5ef5aee858d2245d601431fea9fb5226937b02a0` (its default branch on December 3, 2026). The Android version uses native Android views and Canvas drawing, with no WebView or remote application backend.

| File | Responsibility |
| --- | --- |
| `MainActivity.kt` | Native screens, settings, optional location, background tasks, lifecycle management |
| `SkyMapView.kt` | Native touch chart and Moon phase drawing |
| `SkyModel.kt` | On-device geometry, visibility model, target ranking, session selection |
| `Catalog.kt` | Bundled catalog loading, observing descriptions, object links |
| `SkyServices.kt` | HTTPS data requests, forecast coverage, atlas decoding/cache, darker-area search |
| `app/src/main/assets/catalog/` | Original catalogs, link audit, descriptions and data credits |
| `vendor/astronomy/` | Unmodified Astronomy Engine Kotlin source, version 2.1.19, MIT license |

The scalar visibility model is ported from `noxorbis/ranking.py`, including equipment aperture, atmospheric extinction, target size, twilight, moonlight, and forecast cloud gaps. Chart, rankings and observing windows share this model. Session times use elapsed UTC instants, including across daylight-saving changes. Per-object “what to expect” text is exported from `appearance.py` rather than generated at runtime.

**Numerical change from the web application:** Astronomy Engine replaces Python Skyfield/JPL DE421 for a small, fully offline Android build. This is an independent ephemeris implementation, not a byte-for-byte port of DE421. Regression fixtures generated with the original Skyfield/DE421 backend cover northern and southern locations. The supported planning dates remain 1900–2050. Fixed catalog positions are precessed/nutated from J2000; proper motion is not modeled.

**Cloud handling:** Unlike the web list’s very-low-score entries under total cloud, the Android list excludes overcast intervals consistently with the chart and session planner. Missing hourly values never become fabricated clear intervals; a forecast must cover the whole planning interval or is omitted.

**Darker areas:** Candidate atlas pixels are searched within the requested great-circle radius, reduced to 32 geographic sectors, then screened using elevations at three nearby points. This is a heuristic, not a land mask or a guarantee of public access. Flat land can be excluded and water can escape screening. Check the pin, access, weather and local conditions before travelling. Timezone lookup must succeed for a suggested darker area.

## Data and privacy

- OpenNGC by Mattia Verga, **CC BY-SA 4.0**: 238 deep-sky objects (110 Messier and 128 others). The copied/adapted catalog remains under that license; original photometry and sourced visual magnitude estimates stay distinct.
- D3-Celestial by Olaf Frohn, **BSD 3-Clause**: 5,044 stars and constellation lines. Source revision and adaptation credits are retained in `catalog/STARS_README.md` and `catalog/D3_CELESTIAL_LICENSE.txt`.
- Astronomy Engine by Don Cross, **MIT**: source and license under `vendor/astronomy/`; a license copy is also bundled in the app.
- David Lorenz’s Light Pollution Atlas **2025** supplies modeled zenith brightness. These values are not Bortle classes.
- Open-Meteo supplies city search, timezone lookup, elevation and hourly cloud forecasts. External providers receive the queried locations directly; there is no Ulix proxy server. Verify provider terms before commercial distribution.
- Wikipedia and SIMBAD are opened only when a user chooses an external link. No article text is downloaded or bundled.

The app requests internet access and optional **approximate foreground location** only. It has no fine location, background location, storage, notification, or advertising permissions. Location listeners stop after one fix, after a timeout, or when the app leaves the foreground. Device backups are disabled. Locally stored settings and cached forecasts/atlas tiles can be removed by clearing the app’s data.

## Validation

Unit tests cover catalog completeness and magnitude provenance, original-backend geometry/visibility reference fixtures, chart/list consistency, overcast suppression, continuous sessions, daylight-saving sampling, polar daylight, forecast interpolation/coverage, atlas binary decoding, date-line wrapping, and invalid coordinates. An Android instrumentation smoke test exercises an offline plan, native chart, target tab and persisted red-light preference.

This is the first Android implementation, version **0.1.0**. It still needs hands-on observing and device acceptance testing before a store release. It does not include compass/AR aiming, a live camera overlay, custom telescope apertures, or a verified observing-site directory.
