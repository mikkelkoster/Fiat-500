# Klar ↔ Uconnect: platform-neutral API spec

How the iOS app talks to Stellantis' Uconnect cloud, written so it can be ported to Kotlin
without reading Swift. Source of truth: `FiatPreheat/Uconnect/*.swift` and
`FiatPreheat/App/CarModel.swift` (as of 1.3.3 work, Dec 2026).

There is no public API. Everything here mirrors what the brand apps send, as documented by the
open-source py-uconnect project. Stellantis can change it at any time. The keys below are the
brand apps' public client keys (from py-uconnect), not secrets of ours.

Only a 2022 Fiat 500e (EU) has been tested by us. Notes marked *seen* come from that car.

---

## 1. Configuration per brand and region

Two backends: **EU/Asia** (`sdpr-01`, AWS `eu-west-1`) and **Americas** (`sdpr-02`, AWS `us-east-1`).
Asia uses the EU backend with its own login host.

| Field | EU / Asia | North America |
|---|---|---|
| AWS region | `eu-west-1` | `us-east-1` |
| tokenURL | `https://authz.sdpr-01.fcagcv.com/v2/cognito/identity/token` | `https://authz.sdpr-02.fcagcv.com/v2/cognito/identity/token` |
| apiURL | `https://channels.sdpr-01.fcagcv.com` | `https://channels.sdpr-02.fcagcv.com` |
| apiKey (x-api-key for apiURL and tokenURL) | `2wGyL6PHec9o1UeLPYpoYa1SkEWqeBur9bLsi24i` | `OgNqp2eAv84oZvMrXPIzP8mR8a6d9bVm1aaH9LqU` |
| authURL (PIN) | `https://mfa.fcl-01.fcagcv.com` | `https://mfa.fcl-02.fcagcv.com` |
| authKey (x-api-key for authURL) | `JWRYW7IYhW9v0RqDghQSx4UcRYRILNmc8zAuh5ys` | `fNQO6NjR1N6W0E5A6sTzR3YY4JGbuPv48Nj9aZci` |
| locale header | `de_de` | `en_us` |
| cognitoURL | `https://cognito-identity.<awsRegion>.amazonaws.com/` | same pattern |

Login (Gigya) host and API key per brand/region:

| Brand | Region | Gigya URL | Gigya API key |
|---|---|---|---|
| Fiat | EU | `https://loginmyuconnect.fiat.com` | `3_mOx_J2dRgjXYCdyhchv3b5lhi54eBcdCTX4BI8MORqmZCoQWhA0mV2PTlptLGUQI` |
| Fiat | NA | `https://login-us.fiat.com` | `3_WfFvlZJwcSdOD0LFQCngUV3W390R4Yshpuq3RsZvnV4VG0c9Q6R0RtDwcXc8dTrI` |
| Fiat | Asia | `https://login-iap.fiat.com` | `4_YAQNaPqdPEUbbzhvhunKAA` |
| Jeep | EU | `https://login.jeep.com` | `3_ZvJpoiZQ4jT5ACwouBG5D1seGEntHGhlL0JYlZNtj95yERzqpH4fFyIewVMmmK7j` |
| Jeep | NA | `https://login-us.jeep.com` | `3_5qxvrevRPG7--nEXe6huWdVvF5kV7bmmJcyLdaTJ8A45XUYpaR398QNeHkd7EB1X` |
| Jeep | Asia | `https://login-iap.jeep.com` | `4_zqGYHC7rM8RCHHl4YFDebA` |
| Alfa Romeo | EU | `https://login.alfaromeo.com` | `3_h8sj2VQI-KYXiunPq9a1QuAA4yWkY0r5AD1u8A8B1RPn_Cvl54xcoc2-InH5onJ1` |
| Alfa Romeo | NA | `https://login-us.alfaromeo.com` | `3_FSxGyaktviayTDRcgp9r9o2KjuFSrHT13wWNN9zPrvAGUCoXPDqoIPOwlBUhck4A` |
| Alfa Romeo | Asia | `https://login-iap.alfaromeo.com` | `4_PSQeADnQ4p5XOaDgT0B5pA` |
| Maserati | EU | `https://login.maserati.com` | `3_rNbVuhn2gIt3BnLjlGsJcMo26Lft3avDne_FLRT34Dy_9OxHtCVOnplwY436lGZa` |
| Maserati | NA | `https://login-us.maserati.com` | `3_nShL4-O7IL0OGqroO8AzwiRU0-ZHcBZ4TLBrh5MORusMo5XYxhCLXPYfjI4OOLOy` |
| Maserati | Asia | `https://accounts.au1.gigya.com` | `4_uwF-in6KF-aMbEkPAb-fOg` |
| Chrysler | NA | `https://login-us.chrysler.com` | `3_cv4AzHkJh48-cqwaf_Ahcg1HnsmQqz1lm0sOdVdHW5FjT3m6SyywywOBaskBQqwn` |
| Dodge | NA | `https://login-us.dodge.com` | `4_dSRvo6ZIpp8_St7BF9VHGA` |
| Ram | NA | `https://login-us.ramtrucks.com` | `3_7YjzjoSb7dYtCP5-D6FhPsCciggJFvM14hNPvXN9OsIiV1ujDqa4fNltDJYnHawO` |
| Abarth | all | same as Fiat | same as Fiat |
| Lancia | EU only | same as Jeep | same as Jeep |

Regions offered per brand: Fiat, Jeep, Alfa Romeo, Maserati, Abarth: EU, NA, Asia.
Chrysler, Dodge, Ram: NA only. Lancia: EU only. (Abarth and Lancia are untested by us.)

`brandCode` (vehicle-list filter): NA always `ALL`. EU/Asia: Fiat/Abarth `FIAT`, Jeep/Lancia
`REST`, Alfa Romeo `ALFAROMEO`, Maserati `MASERATI`.

Remote-package name shown to users: Fiat, Jeep, Alfa Romeo, Maserati, Abarth, Lancia
"My Remote"; Chrysler, Dodge, Ram "Uconnect Services". (Lancia's real name is unverified.)

### Sign-in across regions

The user picks only the brand. Regions are tried in order: the phone's likely region first
(country `US CA PR MX` → NA; `JP KR CN TW HK SG MY TH ID PH VN IN AU NZ` → Asia; anything
else or unknown → EU), then the brand's other regions in the order listed above.

For each region: set the account, call the vehicle list (§4.1).
- Login error → remember the first one, try the next region.
- Any other error (e.g. HTTP 5xx) → stop and show it.
- Zero vehicles and not the last region → remember this account as a fallback, try the next.
- Vehicles found → save account (email, password, PIN, brand, region) in secure storage. Done.

If no region found cars but one signed in with an empty list, use that one. Otherwise throw
the first login error.

---

## 2. Common HTTP behaviour

Every request:
- `User-Agent: Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148`
- Cookies accepted and kept in a per-session jar (Gigya needs them). A fresh jar on reset.
- Timeouts: 20 s per request, 40 s for the whole exchange.
- Non-2xx → error with status code and body text. **401 or 403 also drops the AWS credentials**
  so the next call signs in again.
- Empty 2xx body → `{}`. Otherwise the body must be a JSON object.

"Client headers" (all calls to tokenURL, apiURL and authURL):

```
Content-Type: application/json
x-clientapp-name: CWP
x-clientapp-version: 1.0
clientrequestid: <16 random hex chars, new per request>
x-api-key: <apiKey, or authKey for authURL>
locale: <de_de | en_us>
x-originator-type: web
```

Numbers in responses can arrive as JSON numbers or numeric strings. Read both everywhere.

---

## 3. Login (Gigya → Cognito → AWS)

Parameters go in the **query string** for all Gigya calls (also the POSTs), percent-encoded
with only RFC 3986 unreserved characters left as-is (`A–Z a–z 0–9 - . _ ~`).

"Gigya defaults" added to steps 2–3 (caller's values win on conflict):

```
targetEnv=jssdk  loginMode=standard  sdk=js_latest  authMode=cookie
sdkBuild=12234   format=json         APIKey=<gigya api key>
```

Each Gigya reply must have `statusCode == 200` (number or string), else login fails with
`errorDetails` or `errorMessage`.

1. **Bootstrap**: `GET {gigyaURL}/accounts.webSdkBootstrap?apiKey=<gigya key>`. Sets cookies.
2. **Login**: `POST {gigyaURL}/accounts.login` with `loginID=<email>`, `password=<password>`,
   `sessionExpiration=300`, `include=profile,data,emails,subscriptions,preferences` + defaults.
   Read `UID`, `sessionInfo.login_token`, and optionally `profile.firstName` (used to greet).
3. **JWT**: `POST {gigyaURL}/accounts.getJWT` with `login_token=<token>`,
   `fields=profile.firstName,profile.lastName,profile.email,country,locale,data.disclaimerCodeGSDP`
   + defaults. Read `id_token`.
4. **Cognito identity**: `POST {tokenURL}`, client headers with apiKey, body
   `{"gigya_token": "<id_token>"}`. **Not SigV4-signed.** Read `Token`, `IdentityId`.
5. **AWS credentials**: `POST {cognitoURL}` with headers
   `Content-Type: application/x-amz-json-1.1`,
   `X-Amz-Target: AWSCognitoIdentityService.GetCredentialsForIdentity`, body
   `{"IdentityId": "<id>", "Logins": {"cognito-identity.amazonaws.com": "<Token>"}}`.
   Read `Credentials.AccessKeyId`, `SecretKey`, `SessionToken`, `Expiration` (epoch seconds).

Keep `UID` + credentials in memory only. Reuse while `Expiration` is more than 5 minutes away;
otherwise sign in again. Only one sign-in may run at a time: concurrent callers wait for the
one in flight (they otherwise trample each other's cookies).

Map login errors for the user: a reason containing `invalid loginID` or `invalid password`
→ "Wrong email or password. Check that they work in your car brand's app."

---

## 4. Signed API calls

All calls to apiURL and authURL: client headers, JSON body if any, then **AWS SigV4**,
service `execute-api`, region = the config's AWS region.

SigV4 details as implemented (`SigV4.swift`, checked against AWS test vectors):
- Set `x-amz-date` (`yyyyMMdd'T'HHmmss'Z'`, UTC), `x-amz-security-token` (SessionToken),
  `x-amz-content-sha256` (hex SHA-256 of the body, or of empty data).
- **Signed headers: `host` plus every `x-amz-*` header**, lower-cased, values trimmed. The other
  client headers are sent but not signed.
- Canonical path: the percent-encoded path as sent. Canonical query: the raw `k=v` pairs split
  on `&`, sorted as strings. (Klar builds the query sorted by key and percent-encoded, as above.)
- Standard key derivation `AWS4<secret>` → date → region → service → `aws4_request`.
- `Authorization: AWS4-HMAC-SHA256 Credential=<AKID>/<date>/<region>/execute-api/aws4_request, SignedHeaders=<…>, Signature=<hex>`

Below, `{uid}` is the Gigya UID, `{vin}` the car. Paths are appended to apiURL unless noted.

### 4.1 Vehicle list
`GET /v4/accounts/{uid}/vehicles?brand=<brandCode>&sdp=ALL&stage=ALL`

From `vehicles[]`: `vin`, `nickname`, `modelDescription` (fallback `make`), `vehicleImageURL`.
`services[]`: keep those with `vehicleCapable == true`; `service` codes with
`serviceEnabled == true` are **enabled**, the rest **disabled** (needs the brand plan).
Fetch this on every status refresh: the list changes when the brand subscription changes.

Command availability: if the car lists neither enabled nor disabled services, allow
everything. Else enabled → available; disabled → "needs subscription"; absent → unsupported.
Derived choices:
- Boot: `ROLIFTGATEUNLOCK` if listed and `ROTRUNKUNLOCK` is not, else `ROTRUNKUNLOCK`.
  Re-lock: the matching lock command if listed, else `RDL` (central locking).
- Find: `ROLIGHTS` unless only `HBLF` (horn + lights) is listed.

### 4.2 Status
`GET /v3/accounts/{uid}/vehicles/{vin}/status/` (trailing slash)

| Field read | Meaning |
|---|---|
| `evInfo.battery.stateOfCharge` | % |
| `evInfo.battery.distanceToEmpty.value` / `.unit` | range |
| `evInfo.battery.chargingStatus` | see §7 |
| `evInfo.battery.plugInStatus` | bool, or string: `"TRUE"` or contains `PLUGGED_IN` |
| `evInfo.battery.timeToFullyChargeL2`, `…L3`, `…L1` | minutes; first one > 0 (−1 = n/a) |
| `timestamp` | ms epoch of the car's own last report |
| `vehicleInfo.fuel` (or top-level `fuel`): `fuelAmountLevel` or `fuelLevel`, `distanceToEmpty.value/unit` | fuel cars / PHEV |
| `vehicleInfo.odometer.odometer.{value,unit}` | km (unit starting `mi` → ×1.609) |
| `vehicleInfo.daysToService` | days |
| `vehicleInfo.distanceToService.distanceToService.{value,unit}` | km |
| `vehicleInfo.batteryInfo.batteryVoltage.value` | 12 V battery |
| `vehicleInfo.tripsInfo.trips[]`: `name` ("TripA"→"A"), `totalDistance.{value,unit}` | trip meters |
| any key with "temp" | §7 temperatures |
| `evInfo.<schedule field>` | the car's timer slots, §6 |

Then, best effort (failure leaves lock state unknown, never fails the refresh):
`GET /v1/accounts/{uid}/vehicles/{vin}/remote/status`
- `doors.*.status`: all `LOCKED` → locked; any other → unlocked; no doors → unknown.
- `trunk.status` (or `liftgate.status`): `LOCKED` or not.

### 4.3 Location
`GET /v1/accounts/{uid}/vehicles/{vin}/location/lastknown`
→ `latitude`, `longitude` (numbers or strings; both 0 = no position), `timeStamp` (ms),
`isLocationApprox` (bool).

### 4.4 Trips (eco-coaching)
`POST /v2/accounts/{uid}/vehicles/{vin}/ecocoaching/get-trips/`. The body shape is unknown, so
Klar tries in order, moving on only on HTTP 400:
`{}`, `{"vin": vin}`, `{"startTime": ms, "endTime": ms}` (last 30 days),
`{"startDate": iso, "endDate": iso}`, `{"fromDate": iso, "toDate": iso}`.
If all fail: `POST …/ecocoaching/get-last-trip/` with `{}`.
The reply is parsed loosely (`Trip.list` in CarData.swift): find the first list whose items
have a key with `distance`/`mileage`/`odometer`, flatten nested keys, and pick start time,
distance (unit `mi`/`m` converted), duration (seconds unless ≤ 600), consumption, score.

### 4.5 Car picture
`POST /v4/accounts/{uid}/vehicles/{vin}/image/` with
`{"imageURLs": [{"id": vin, "width": 1200, "height": 640, "resp": "png"}]}` → first string
starting with `http` anywhere in the reply.

### 4.6 Notifications feed (used for command results, §5.3)
`GET /v1/accounts/{uid}/vehicles/{vin}/notifications?limit=30`
→ `notifications.items[]` with `correlationId`, `notification.data.status`.

---

## 5. Remote commands

### 5.1 PIN token (before every command)
`POST {authURL}/v1/accounts/{uid}/ignite/pin/authenticate`, signed, with **authKey** as
`x-api-key`, body `{"pin": "<base64 of the PIN's UTF-8 bytes>"}` → `token`.
No token → "PIN not accepted. Use the PIN you chose in your car brand's app."

### 5.2 Send
`POST /{version}/accounts/{uid}/vehicles/{vin}/{path}` with
`{"command": "<command>", "pinAuth": "<token>"}`.
Success = `responseStatus == "pending"` and a `correlationId`. Otherwise rejected with
`debugMsg` (or the raw reply).

| Command | Code | Endpoint | Fallback on HTTP 403 |
|---|---|---|---|
| Climate on | `ROPRECOND` | v1 `remote` | – |
| Climate off | `ROPRECOND_OFF` | v1 `remote` | – |
| Lock | `RDL` | v1 `remote` | – |
| Unlock | `RDU` | v1 `remote` | – |
| Lights | `ROLIGHTS` | v1 `remote` | – |
| Horn + lights | `HBLF` | v1 `remote` | – |
| Boot unlock / lock | `ROTRUNKUNLOCK` / `ROTRUNKLOCK` | v2 `remote` | – |
| Liftgate unlock / lock | `ROLIFTGATEUNLOCK` / `ROLIFTGATELOCK` | v2 `remote` | v1 `remote` (untested) |
| Charge now | `CNOW` | v1 `ev/chargenow` | command `START_CHARGE`, v4 `ev/chargenow` |
| Wake (deep refresh) | `DEEPREFRESH` | v1 `ev` | command `DEEPREFRESH` (not `DEEPREFRESH2`), v2 `ev` |
| Locate | `VF` | v1 `location/` (trailing slash) | – |

On 403, sign in again (the 403 dropped the credentials), then send the fallback once.
The service code in the vehicle's `services` list is the same string as the command code.

### 5.3 Waiting for the result
Poll every 3 s, up to 90 s (climate start: if still unknown, keep checking in the background
for 300 s more, and cancel "climate on" if it turns out failed):

1. `GET /v1/accounts/{uid}/vehicles/{vin}/remote/{correlationId}/status/` → `status`
   (or `responseStatus`). Some accounts get 404 here; then:
2. The notifications feed (§4.6): the item with the same `correlationId`; its
   `notification.data.status`. An item found but unreadable counts as failed.

Result parsing (case-insensitive):
- `success`, `succeeded`, `completed`, `complete` → succeeded
- `failure`, `failed`, `error`, `rejected`, or containing `fail`, `reject`, `error`, `denied`,
  `not_executed`, `notexecuted`, `timeout`, `aborted` → failed
- anything else → still waiting. Deadline passes → unknown.

### 5.4 After a confirmed command
- Lock → doors and boot locked; Unlock → doors unlocked; boot/liftgate commands → boot state.
  Keep this override until a status report *newer* than the command arrives (otherwise the next
  poll puts back the old "unlocked" from before the command).
- Locate → read location. Deep refresh / charge now → refresh status.
- Climate is assumed to run 15 minutes from the accepted start (no reliable state from the car).

### 5.5 Waking the car (on pull-to-refresh only)
Only when the last car report is over 30 minutes old. Never automatically on app open: each
`VF` makes the brand app post "Vehicle location has been updated", which reads like tracking.
1. `DEEPREFRESH` if available, the car isn't known to be unplugged, and it wasn't refused in
   the last 7 days. A 403 whose body mentions `plugged` is temporary (*seen*: "Deep refresh not
   allowed if the vehicle is not plugged-in"); any other 403 → don't try again for 7 days.
2. Else, or if that got no answer, `VF` (locate).
On success: refresh status; if the report timestamp hasn't moved, wait 20 s and refresh again.

---

## 6. The car's own timers (schedules)

Several generations of schedule service. Pick the first whose command is in the car's enabled
services; failing that, the first whose field is a non-empty list in `evInfo`:

| Command | Version | Path | Field in `evInfo` and in the body |
|---|---|---|---|
| `CPCOOP` | v4 | `ev/schedule/` | `chargeSchedulesV4` |
| `BCPCHRG`, `BCPPLUS`, `CPCHRG2`, `CPPLUSPHEV`, `CPPLUSBEV` | v3 | `ev/schedule/` | `chargeSchedulesV3` |
| `CPPLUS` | v2 | `ev/schedule/` | `schedules` |
| `CP` | v1 | `ev/chargeschedule/` | `chargeSchedules` |

Klar does not write v1 (treated as "car has no timers"; schedules fall back to notifications).

Write: `POST /{version}/accounts/{uid}/vehicles/{vin}/{path}` with
`{"command": <cmd>, "pinAuth": <token>, <field>: [all slots]}` → `correlationId`, then wait as
in §5.3. Always send **every** slot, each changed in place so unknown fields survive.

Slot fields (500e, *seen*): `scheduleType` (`CHARGE`/`CLIMATE`), `startTime`, `endTime`
(`HH:mm`, keep `HH:mm:ss` if the car used seconds), `enableScheduleType`, `repeatSchedule`,
`scheduledDays.{sunday…saturday}` booleans, optional `cabinPriority`, `chargeToFull`.
Some cars use `enabled` or `active` instead of `enableScheduleType`.
- Climate timer = "ready by": the car keeps only `endTime` and starts itself in time
  (on the 500e `startTime` comes back as 00:00).
- An empty slot: `CHARGE`, 00:00–00:00, off, repeat, no days.
- Klar only takes slots that are off or already its own, never one the owner set in the car,
  and keeps re-clearing slots it gave back until the car reports them off. Algorithm:
  `CarTimerSlot.plan` in CarData.swift (pure, unit-tested; port it as-is).

---

## 7. Known quirks

- **0 % glitch** (*seen* 2026-11-11): battery 0 % with range > 5 km is a blank, not an empty
  car. Keep the previous real level (≥ 1 %) or show none; don't trigger low-battery alerts.
- **Charging strings vary**: `CHARGING`, `CHARGING_AC`, `Charging in progress`, `NOT_CHARGING`,
  `CHARGE_COMPLETE`. Upper-case, spaces → `_`. Starts with `NOT`/`NO_` or contains `COMPLETE`,
  `IDLE`, `STOP`, `DISCONNECT` → not charging; contains `CHARGING` or `IN_PROGRESS` → charging.
  Non-string → use it as a bool if it is one.
- **Temperatures**: not seen on a 500e. Search the whole status for keys whose path contains
  `temp` (not `unit`); a sibling `unit`/`temperatureUnit` starting with `F` → convert to °C.
  Path containing target/setpoint/settemp/set_temp/desired/requested → target; else
  cabin/inside/interior/internal/incar → cabin; outside/outdoor/exterior/external/ambient → outside.
- **DEEPREFRESH naming**: the v2 `ev` endpoint wants the command `DEEPREFRESH`. Fiat answers 400
  "must be DEEPREFRESH" to `DEEPREFRESH2`, which py-uconnect sends (*seen* 2026-10-18).
- **INVALID_TOKEN**: a 403 with `INVALID_TOKEN` can come before expiry. Reset the whole sign-in
  (new cookie jar, new tokens) and retry the status read once.
- **Hanging connections** after the app was in the background over 5 minutes: drop the HTTP
  session and open a new one (keep the sign-in).
- **Slow backend**: a status read over 40 s is shown as "didn't answer". The UI spinner gives up
  after 25 s but late answers still update the numbers.
- **Lock state is only as fresh as the last report**: older than 30 minutes → show unknown
  (the key fob changes it without telling the cloud).
- **Service list `SERVICE_NOT_SUPPORTED`** in an error body → "the brand plan doesn't include it".
- **Units**: range `unit`, odometer `unit` may be miles. Default to miles for NA accounts.

## 8. Polling (what the iOS app does)

- In the foreground: status + location on open, then status every 60 s (30 s while charging).
- Back in front after > 5 min: new HTTP session first.
- Background: iOS background refresh reads status for alerts and schedules (Android:
  WorkManager; exact timing will differ).
- While charging, the % between reports is estimated locally (CarModel `estimatedCharge`).
