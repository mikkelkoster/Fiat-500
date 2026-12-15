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
   stale/package cards, schedule tile, weather, the paid gate on Unlock (step 3).
3. Schedules (car timers), alerts, trial + Play Billing.
4. Widgets, trips, arrival estimate; later Wear OS / Android Auto.
