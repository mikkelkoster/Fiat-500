# Releasing Klar for Android

Everything here is done by hand in Google's consoles; nothing in the repo creates or changes
anything there. Package name: `dk.koster.klar`. Version: `versionName` is read from
`project.yml`'s `MARKETING_VERSION` (so both stores show the same number), `versionCode` is set
in `android/app/build.gradle.kts` and must go up by one for every upload.

## 1. Google Play developer account

1. Sign up at https://play.google.com/console (one-time USD 25). Choose **Personal** or
   **Organisation**. A new personal account must run a **closed test with at least 12 testers
   for 14 days** before it may apply for production; an organisation account (needs a D-U-N-S
   number) skips that.
2. Verify identity, and add a **payments profile** (Settings › Payments profile) — required
   before you can sell subscriptions. Fill in the merchant address and bank account for payouts.
3. Under the payments profile, complete tax info (and, for the EU, the VAT details Google asks for).

## 2. Create the app

All apps › **Create app**: name "Klar: Car Remote", default language English (United Kingdom)
or English (US), App, Free (the subscription is in-app), accept the declarations.

## 3. Signing

1. Create an upload key once, and keep it (and its passwords) outside the repo, backed up:
   ```
   keytool -genkeypair -v -keystore ~/keys/klar-upload.jks -alias klar-upload \
     -keyalg RSA -keysize 4096 -validity 10000
   ```
2. Add to `android/local.properties` (gitignored; never commit it or the `.jks`):
   ```
   KLAR_KEYSTORE=/Users/you/keys/klar-upload.jks
   KLAR_KEYSTORE_PASSWORD=…
   KLAR_KEY_ALIAS=klar-upload
   KLAR_KEY_PASSWORD=…
   ```
   (or the same names as environment variables on a build machine). Without them the release
   build is signed with the debug key: fine for checking R8, refused by Play.
3. Build the bundle: `cd android && ./gradlew :app:bundleRelease` →
   `app/build/outputs/bundle/release/app-release.aab`.
4. On the first upload accept **Play App Signing** (Google holds the app signing key, you keep
   the upload key). Afterwards, Setup › App signing shows the **app signing key's SHA-1** —
   needed for the Maps key restriction below.
5. Keep `app/build/outputs/mapping/release/mapping.txt` from each build; Play asks for it
   (App bundle explorer › Downloads › ReTrace mapping) so crash traces are readable. With an
   AAB it's included automatically.

## 4. Subscriptions

Monetise › Products › **Subscriptions** (needs the payments profile, and an uploaded build that
includes Play Billing — upload to internal testing first, then come back):

| Product id | Base plan | Price | Renewal |
|---|---|---|---|
| `klar_plus_monthly` | `monthly` (auto-renewing, 1 month) | DKK 19 | monthly |
| `klar_plus_yearly` | `yearly` (auto-renewing, 1 year) | DKK 149 | yearly |

- The ids must match `model/Unlock.kt` exactly. Activate each base plan.
- Set DKK as the base price and let Play convert for other countries (or set EUR/USD by hand to
  match the App Store tiers).
- Do **not** add a free-trial offer: Klar's 14-day trial is in the app (`Unlock.kt`); a Play
  trial would stack on top of it. (Grace period: on, 3 days, is fine.)
- Name/description for each: "Klar" / "Climate, schedules, locking, lights and the boot."
- Monetise › Monetisation setup: turn on **Real-time developer notifications** only if a server
  is added later; Klar has none today, so leave it off.

## 5. App content (Policy › App content)

**Privacy policy**: `https://klar-car.vercel.app/privacy.html` (same page as iOS; check it
mentions Android, Google Play Billing, location during trips, Google Maps and Open-Meteo).

**Ads**: No ads.

**App access**: Restricted. Reviewers need a car-brand account with a connected car, which they
won't have. Say: "Tap *Try with a sample car* on the first screen: every screen works with a
pretend car and nothing is sent anywhere." (No login to hand over.)

**Content rating** (IARC questionnaire): category *Utility, Productivity, Communication or
Other*; answer No to violence, sexuality, language, controlled substances, gambling; "Does the
app share the user's current physical location with other users?" No; users can't interact
or exchange content; no unrestricted internet browsing; it does have digital purchases
(subscription). Expected result: Everyone / PEGI 3.

**Target audience**: 18 and over (it controls a car and is sold by subscription). Not
designed for children; no "Teacher approved".

**News app**: No. **Government app**: No. **Financial features**: None.
**Health**: None. **COVID**: No.

**Data safety** — what the app actually does (no Klar server, no analytics, no crash SDK, no ads):

| Data type | Collected? | Shared? | Why / notes |
|---|---|---|---|
| Personal info › Email address | Yes | No* | Account management, app functionality. The car-brand login (email, password, PIN) is stored encrypted on the phone (Android Keystore) and sent only to the car brand (Stellantis / Uconnect) to sign in. Required. |
| Location › Precise location | Yes | No* | App functionality. The car's position comes from the car brand; the phone's position is used only during a trip the user starts, on the phone, to work out the distance left. With a Maps key, the car's position and the destination go to Google to find the route; the car's position (rounded to ~1 km) goes to Open-Meteo for the outside temperature. Not stored off the phone. Optional (trips work without it). |
| Location › Approximate location | Yes | No* | As above (Open-Meteo gets rounded coordinates). |
| App activity › Other user-generated content | No | | Destinations and favourites stay on the phone. |
| Financial info › Purchase history | No | | Google Play Billing handles the purchase; Klar only asks Play whether a subscription is active. |
| Device or other IDs | No | | |
| App info and performance (crash logs, diagnostics) | No | | No crash reporting SDK. |

\* Sending data to the car brand, Google Maps Platform and Open-Meteo to do what the user asked
counts as a service provider / user-initiated transfer, not "sharing" in Play's terms.

Also answer: data is **encrypted in transit** (HTTPS everywhere) — Yes. Users **can request
deletion** — Yes: signing out deletes the login and all car data from the phone; Klar holds
nothing elsewhere (give the privacy URL as the deletion info page, or add a short "Delete your
data" section to it). Data collection is not optional for email (sign-in), optional for location.

**Permissions declarations**:
- *Foreground service* (Policy › App content › Foreground service permissions): type
  **location** (`FOREGROUND_SERVICE_LOCATION`). Use case: "Navigation — while a trip the user
  started is under way, shows the battery level the car will arrive with and the distance left
  in an ongoing notification; stops at arrival or when the user ends the trip." Play asks for a
  short video: record Where to › Start trip › the notification › End trip on a device.
  WorkManager's expedited work also declares `FOREGROUND_SERVICE` on Android 11 and older
  (data sync, user-initiated: a scheduled climate start, Lock from a notification).
- *Exact alarms* (`SCHEDULE_EXACT_ALARM`): Klar is not an alarm/calendar app, so this is not
  granted by default on Android 14+; Klar asks the user and falls back to an inexact window.
  Play may ask for a declaration: "user-set schedule to start the car's climate at a set time".
- *Location*: foreground only (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`), **no
  background location** — no declaration needed.
- *Notifications* (`POST_NOTIFICATIONS`): runtime permission, asked when an alert is switched on.

## 6. Store listing

Main store listing: name **Klar: Car Remote** (30 chars max), short description (80), full
description — adapt `AppStore/listing.md` (drop Apple Watch, widgets, CarPlay, Live Activities;
say "notification" instead of Live Activity). App icon 512×512 PNG: render
`android/app/src/main/res/drawable/ic_launcher_*` or reuse
`FiatPreheat/Resources/Assets.xcassets/AppIcon.appiconset/icon.png` scaled with
`sips -z 512 512`. Feature graphic 1024×500. Phone screenshots: 2–8, from the emulator
(`android/screenshots/` shows the sample car; take fresh ones at 1080×2400 without debug
banners). Category: **Auto & Vehicles**. Contact email: hello@mikkelkoster.com; website
`https://klar-car.vercel.app/support.html`.

Add the translations (Danish, Spanish, Italian) under Store presence › Main store listing ›
Manage translations.

## 7. Internal test track

1. Testing › **Internal testing** › Create new release › upload `app-release.aab` (versionCode 1).
2. Release name `1.3.3 (1)`, notes "First Android build."
3. Testers: create an email list (up to 100 Google accounts) and copy the opt-in link to them.
4. Add the same accounts under Settings › **License testing** so subscriptions are free test
   purchases (renewing every few minutes) instead of real charges.
5. Each tester opens the opt-in link, accepts, then installs from Play.

Then closed testing (12 testers × 14 days for a new personal account) → production.

## 8. Google Maps key (optional)

Without a key Klar works: place search uses the phone's geocoder, distances are the straight
line × 1.3 (shown as approximate) and Find car / the trip show cards instead of a map. With one:

1. https://console.cloud.google.com → new project "Klar" → attach a billing account (Google's
   monthly free usage covers a small app; set a **budget alert**, e.g. USD 10).
2. APIs & Services › Library: enable **Maps SDK for Android**, **Places API (New)** and
   **Routes API**.
3. Credentials › Create credentials › API key. Restrict it:
   - Application restriction: **Android apps** — package `dk.koster.klar` with the SHA-1 of
     (a) the Play app signing key (Play Console › App signing), (b) your upload key, and
     (c) your debug key for local builds (`keytool -list -v -keystore ~/.android/debug.keystore
     -storepass android`).
   - API restriction: only the three APIs above.
   - Quotas: cap Routes and Places requests per day (e.g. 1,000) so a bug can't run up a bill.
4. Put it in `android/local.properties` as `MAPS_API_KEY=…` (never commit it). It is built into
   the manifest (`com.google.android.geo.API_KEY`, for the map tiles) and `BuildConfig` (for
   the REST calls, which send `X-Android-Package` / `X-Android-Cert` so the Android restriction
   applies to them too).
5. The privacy policy must mention Google Maps Platform once a key ships.

## Before each upload

- `cd android && ./gradlew :core:test :app:testDebugUnitTest :app:bundleRelease`
- Bump `versionCode`; `versionName` follows `project.yml`.
- Install the release build on a device once (`./gradlew :app:installRelease` with the upload
  key) and try sign-in, a command, Where to and the subscription screen: R8 problems only show
  in release builds.
