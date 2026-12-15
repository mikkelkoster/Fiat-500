# Porting Klar to Android: what is logic and what is iOS

Line counts as of Dec 2026. "Port" = rewrite in Kotlin with the same behaviour (and tests).
"Replace" = Android has its own equivalent; rebuild, don't translate.

## Pure logic: port first (shared Kotlin module, unit-tested)

| File | Lines | What |
|---|---|---|
| `FiatPreheat/Uconnect/UconnectConfig.swift` | 201 | Brands, regions, endpoints, keys, commands |
| `FiatPreheat/Uconnect/UconnectClient.swift` | 708 | Login, signed calls, status/commands parsing (uses URLSession → OkHttp/Ktor) |
| `FiatPreheat/Uconnect/SigV4.swift` | 107 | AWS signing (CryptoKit → javax.crypto); has AWS test-vector tests |
| `FiatPreheat/Uconnect/CarData.swift` | 370 | Car timers, trips parsing, slot planning |
| `FiatPreheat/Scheduling/PreheatSchedule.swift` | 76 | Schedule model |
| `FiatPreheatTests/*` | – | Port the tests alongside; they pin the quirks |

## Mixed: logic tangled with iOS state, split when porting

| File | Lines | Logic to keep | iOS part |
|---|---|---|---|
| `FiatPreheat/App/CarModel.swift` | 1090 | Sign-in across regions, refresh, wake, commands, lock override, charge estimate, timer sync | `@Observable`, UserDefaults, Live Activities → ViewModel + DataStore |
| `FiatPreheat/App/Unlock.swift` | 284 | Trial/entitlement rules, which commands are paid | StoreKit 2 → Google Play Billing |
| `FiatPreheat/Scheduling/CarAlerts.swift` | 291 | When to alert (charge done, low battery…) | UserNotifications → NotificationManager |
| `FiatPreheat/Scheduling/ScheduleCoordinator.swift` | 236 | Which schedule fires when | BGTaskScheduler → WorkManager / AlarmManager |
| `FiatPreheat/App/TripTracker.swift` | 804 | Arrival-charge maths, trip end rules | CoreLocation, MapKit, ActivityKit, CarPlay |
| `FiatPreheat/App/Demo.swift` | 78 | Sample-car data | – |
| `Shared/VarmeShared.swift` | 114 | Snapshot model shared with widgets/watch | App Group → Glance widget state |
| `FiatPreheat/Support/Keychain.swift` | 55 | Account storage | Keychain → EncryptedSharedPreferences / Keystore |

## iOS-only: rebuild in Jetpack Compose / Android APIs

- UI: `FiatPreheat/Varme/*` (HomeScreen, Onboarding, Settings, Schedule, Trips, WhereTo, FindCar,
  Unlock, CarHero, components, Theme) and `FiatPreheat/Design/*`: about 5 000 lines → Compose.
- `FiatPreheat/Intents/PreheatIntents.swift`, `Shared/OpenVarmeIntent.swift`: Siri/Shortcuts →
  Android App Actions / Quick Settings tile (later).
- `VarmeWidgets/` → Glance home-screen widgets.
- `VarmeWatch/`, `VarmeWatchComplications/`, `FiatPreheat/Support/WatchLink.swift` → Wear OS
  (not in v1).
- Live Activities, CarPlay, Apple Weather, MapKit routing → Android Auto, a weather API and
  Google Maps/Directions are separate decisions (not in v1).
- `Resources/*.xcstrings` → `strings.xml` per language (da/en/es/it); export with a script.

## Suggested order

1. Kotlin module: config, SigV4 (with the same test vectors), client, parsing, slot planning.
   Verify against a real account from a command-line runner before any UI.
2. Minimal app: sign-in, home (battery, range, lock), climate, lock/unlock, find.
   Done: `model/CarController` (port of CarModel, unit-tested with a fake client), Keystore
   AES-GCM + DataStore account store, sample car, Compose UI (screenshots in android/screenshots).
   Left as TODOs: map tiles (Find shows coordinates + Open in Google Maps), wakeQuietly,
   stale/package cards, weather. (Schedule tile and the paid gate: done in step 3.)
3. Schedules (car timers), alerts, trial + Play Billing.
   Done: schedules written into the car's timer slots (CarController, port of CarModel's sync)
   with ScheduleSheet and the home tile; for cars without timers one exact alarm (inexact
   window if the exact-alarm permission is off) runs the start through WorkManager, and only a
   failed start posts "Climate for HH:MM / Start now". CarAlerts → notification channels, with
   the POST_NOTIFICATIONS ask and a 30-minute periodic read-only WorkManager job (never wakes
   the car). Unlock: 14-day trial, free commands, paywall; `Billing` interface with PlayBilling
   (Play Billing 9.2.1) for release and FakeBilling for debug, tests and the sample car; product
   ids `klar_plus_monthly` / `klar_plus_yearly` in `model/Unlock.kt`. Strings en/da/es/it.
   Not done: grandfathered/one-time unlock (never sold on Android), server-side purchase
   verification, Play free-trial offers (the trial is local, so it restarts on reinstall),
   Settings beyond subscription + alerts + sign out (step 4).
4. Trips, arrival estimate, maps, settings, home cards, icon, release build.
   Done: `core/Trips.kt` (ArrivalEstimate, TripPlan, Geo) and `core/Routing.kt` behind a
   `Routing` interface: `GoogleRouting` (Places autocomplete + details, Routes API, only when
   `MAPS_API_KEY` is in local.properties) or `StraightLineRouting` (the phone's Geocoder, the
   straight line × 1.3 — the iOS fallback's factor — and an assumed 40–70 km/h by length; the
   sheet says the figure is approximate). `model/TripTracker` + `TripLearning` (arrival rules,
   learned correction, short-trip pooling) with the iOS tests ported. Where to → estimate →
   Start trip opens Google Maps or Waze; a location foreground service (`TripService`, only
   while a trip runs, asked for at Start trip; no background-location permission) keeps the
   arrival charge in an ongoing notification instead of a Live Activity. Trips list, full
   Settings (name, plate, km/mi, °C/°F, car numbers, account + PIN, per-app language on 13+,
   support/privacy, version), stale-report and brand-package cards, weather from Open-Meteo
   when the car has no outside temperature, maps-compose maps in Find car and the trip when a
   key exists, adaptive + themed launcher icon and notification icon, R8 release build with
   upload-key signing from local.properties (debug-key fallback). Release steps:
   `docs/android/RELEASE.md`.
   Not done: widgets, Wear OS, Android Auto (later); re-routing during a trip only with Google
   routing; trip learning is checked against the iOS maths, not yet on a real drive.
