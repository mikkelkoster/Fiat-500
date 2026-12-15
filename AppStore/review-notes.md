# Notes for App Review

Paste into App Store Connect → App Review Information → Notes. Leave "Sign-in required"
**off**: the sample car needs no account, and a real account would give control of a real car.

---

Klar works with cars connected to the car maker's remote services, using the account the
owner already has in the brand's own app. A reviewer will not have such a car, so the app
includes a complete sample car:

1. Open the app. On the first screen, tap **Try with a sample car** (below Get started).
2. Every screen and control then works on pretend data, with nothing sent anywhere:
   start the climate (and stop it), swipe between battery and range, pull down to refresh,
   lock and unlock with the slider, Flash lights, Find (map), Boot, Schedule (add, edit, delete),
   Settings, Trips and Alerts.
3. Settings → **Leave sample car** returns to the first screen.

Klar has no servers. The owner's login is stored in the iPhone's keychain and sent only to
the car brand's own servers to sign in. Location is used on the device to show the distance
to the car and is not sent anywhere.

## Background location (trips, guideline 2.5.4)
Background location is used only during a trip the driver starts ("Where to?" → pick a place →
Start trip). While the trip runs, Klar follows the route to keep the "charge on arrival" number
in CarPlay, the Dynamic Island and the Lock Screen up to date as the car drives. The trip ends on
its own when the car is parked at the destination, or when the driver taps Stop; location is not
used in the background at any other time. A screen recording of a trip is attached
(Klar-trip-recording.mp4). With the sample car a trip can be started to see the tile, but location is not used.

Klar is an independent app and is not affiliated with any car maker; Settings says so.

## Weather (Apple Weather / WeatherKit)
When the car doesn't report its own temperature, the home screen shows the outside temperature at the car's parked position from Apple Weather ("3° outside", under the battery gauge). The Apple Weather mark ( Weather) and a "Legal" link to Apple's legal attribution page sit directly under it, and again at the bottom of Settings. With the sample car the temperature and attribution show the same way.
