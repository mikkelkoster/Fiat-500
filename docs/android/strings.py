# Builds android/app/src/main/res/values*/strings.xml from FiatPreheat/Resources/Localizable.xcstrings.
# Usage, from the repo root: python3 docs/android/strings.py .
import json, re, sys, os
root = sys.argv[1]
cat = json.load(open(os.path.join(root, 'FiatPreheat/Resources/Localizable.xcstrings')))['strings']
LANGS = ['da', 'es', 'it']

# (android name, catalog key). A key not in the catalog needs MANUAL translations below.
S = [
 ('welcome_title', 'Your EV.\nIn your hands.'),
 ('feature_charge', 'Charge'), ('feature_range', 'Range'), ('feature_climate', 'Climate'),
 ('feature_lock', 'Lock & unlock'), ('feature_find', 'Find on map'), ('feature_lights', 'Flash lights'),
 ('get_started', 'Get started'), ('try_sample', 'Try with a sample car'), ('works_with', 'Works with'),
 ('step_1_of_2', 'Step 1 of 2'), ('step_2_of_2', 'Step 2 of 2'),
 ('brand_title', 'Which car do you drive?'),
 ('brand_body', "Klar signs in with the account you already use in your car brand's app."),
 ('continue_', 'Continue'),
 ('sign_in_title', 'Sign in to %@'),
 ('sign_in_body', 'Klar reaches your car through your %@ account. Use the same login and PIN as the %@ app.'),
 ('needs_package', 'Needs %@'),
 ('package_explainer', "%@'s subscription for controlling the car from your phone. Without it, Klar shows the battery and range only."),
 ('email', 'Email'), ('password', 'Password'), ('pin', '4-digit PIN'),
 ('pin_hint', "The PIN is the one you chose in the %@ app. Make sure that app works first: if it can't reach your car, Klar can't either."),
 ('sign_in', 'Sign in'), ('signing_in', 'Signing in…'),
 ('login_stays', 'Your login stays encrypted on this phone and goes only to %@. Klar has no servers of its own.'),
 ('back', 'Back'),
 # Home
 ('nothing_sent', 'Nothing is sent to a car'), ('loading', 'Loading…'),
 ('couldnt_reach_pull', "Couldn't reach the car · pull to retry"),
 ('updated_at', 'Updated %@'), ('reported_at', 'Reported %@'), ('old_numbers', 'Old numbers · from %@'),
 ('yesterday_at', 'yesterday %@'),
 ('battery', 'Battery'), ('charging', 'Charging'), ('not_charging', 'Not charging'), ('range', 'Range'), ('fuel', 'Fuel'),
 ('climate', 'Climate'), ('connecting', 'Connecting to the car…'), ('climate_on_min', 'Climate on · %lld min'),
 ('stopping', 'Stopping…'), ('stop', 'Stop'), ('charge_now', 'Charge now'),
 ('flash_lights', 'Flash lights'), ('horn_lights_tile', 'Horn & lights'), ('flashing', 'Flashing…'), ('honking', 'Honking…'),
 ('find', 'Find'), ('locating', 'Locating…'), ('boot', 'Boot'), ('liftgate', 'Liftgate'), ('unlocked_tile', 'Unlocked'),
 ('unlocking_tile', 'Unlocking…'), ('locking_tile', 'Locking…'),
 ('slider_locked', 'LOCKED · SWIPE TO UNLOCK'), ('slider_unlocked', 'UNLOCKED · SWIPE TO LOCK'),
 ('slider_lock', '‹ LOCK'), ('slider_unlock', 'UNLOCK ›'), ('slider_unlocking', 'UNLOCKING'), ('slider_locking', 'LOCKING'),
 ('toast_couldnt_reach', "Couldn't reach the car"),
 ('toast_battery_too_low', 'Battery too low for the climate'),
 ('toast_battery_too_low_detail', 'The car saves its charge for driving. Plug in and try again.'),
 ('toast_not_accepted', "The car didn't accept it"),
 ('toast_climate_blocked', 'Fiat may block climate after two starts without a drive. A short drive resets it.'),
 ('toast_asleep', 'It may be asleep or out of coverage. Try again in a minute.'),
 ('done', 'Done'), ('sent', 'Sent'), ('not_confirmed', "The car hasn't confirmed yet."),
 ('ok_climate_on', 'Climate on'), ('ok_climate_off', 'Climate off'), ('ok_locked', 'Locked'), ('ok_unlocked', 'Unlocked'),
 ('ok_lights', 'Lights flashed'), ('ok_boot_unlocked', 'Boot unlocked'), ('ok_boot_locked', 'Boot locked'),
 ('ok_liftgate_unlocked', 'Liftgate unlocked'), ('ok_liftgate_locked', 'Liftgate locked'), ('ok_horn', 'Horn and lights'),
 ('ok_charging', 'Charging started'), ('ok_refresh', 'Updated from the car'), ('ok_locate', 'Location updated'),
 ('sent_climate_on', 'Climate sent'), ('sent_climate_off', 'Stop sent'), ('sent_lock', 'Lock sent'), ('sent_unlock', 'Unlock sent'),
 ('sent_lights', 'Lights sent'), ('sent_boot_unlock', 'Boot unlock sent'), ('sent_boot_lock', 'Boot lock sent'),
 ('sent_liftgate_unlock', 'Liftgate unlock sent'), ('sent_liftgate_lock', 'Liftgate lock sent'), ('sent_horn', 'Horn sent'),
 ('sent_charge', 'Charge now sent'), ('sent_refresh', 'Update requested'), ('sent_locate', 'Location requested'),
 ('low_battery_title', 'Battery at %@ %%'),
 ('low_battery_message', "The car usually won't run the climate below %lld %% unless it's plugged in, to save charge for driving. Plug it in, then start the climate."),
 ('try_anyway', 'Try anyway'), ('cancel', 'Cancel'),
 ('couldnt_update', "Couldn't update"), ('fiat_slow', 'Fiat is slow to answer'), ('fiat_slow_detail', 'The numbers update if it does.'),
 ('fiat_didnt_answer', "Fiat didn't answer. Pull down to try again."),
 ('inside_temp', 'Inside %@'), ('outside_temp', '%@ outside'), ('low_12v', '12 V low · %@ V'),
 ('settings', 'Settings'), ('sign_out', 'Sign out'), ('leave_sample', 'Leave sample car'), ('switch_car', 'Switch car'),
 ('my_car', 'My car'), ('sample_car', 'Sample car'), ('car', 'Car'), ('close', 'Close'),
 # Find
 ('find_car', 'Find car'), ('loading_position', 'Loading the last known position…'), ('directions', 'Directions'),
 ('update', 'Update'), ('asking_car', 'Asking the car…'), ('seen_ago', 'seen %@'),
 ('open_in_maps', 'Open in Google Maps'),
 # Text from :core (KlarStrings)
 ('region_europe', 'Europe'), ('region_north_america', 'US and Canada'), ('region_asia', 'Asia and Pacific'),
 ('fiat_package_help', "Older cars need My Remote. Newer ones need Connect PLUS, which includes it. Connect ONE, the free plan, and My Car show the battery but can't control the car."),
 ('missing_account', 'Add your car brand account in Settings first.'),
 ('wrong_email_or_password', "Wrong email or password. Check that they work in your car brand's app."),
 ('login_failed', 'Login failed: %@'),
 ('service_not_supported', "The car brand says this car's subscription doesn't include that. It needs the brand's paid remote-control plan: My Remote, or Connect PLUS on newer Fiats (the free Connect ONE doesn't include it), or Uconnect Services in North America."),
 ('server_returned', 'Server returned %lld. %@'),
 ('command_rejected', 'The car rejected the command: %@'),
 ('unexpected_response', 'Unexpected response: %@'),
 ('pin_not_accepted', "PIN not accepted. Use the PIN you chose in your car brand's app."),
 # Schedules (step 3)
 ('schedule', 'Schedule'), ('ready_when_you_leave', 'Ready when you leave'), ('try_again', 'Try again'),
 ('also_on_in_car', 'Also on in the car'), ('turn_off', 'Turn off'), ('saving_to_car', 'Saving to the car…'),
 ('saved_in_car', 'Saved in the car. It runs on time, even with your phone off.'),
 ('sync_failed', "Couldn't save to the car. %@ Until then, Klar starts the climate from your phone."),
 ('sync_unsupported', "This car can't keep timers, so Klar starts the climate from your phone."),
 ('sync_some', 'The car has room for %lld. Klar starts the others from your phone.'),
 ('sync_reminders', 'Klar starts the climate from your phone.'),
 ('add_schedule', 'Add schedule'), ('new_schedule', 'New schedule'), ('edit_schedule', 'Edit schedule'),
 ('leave_at', 'Leave at'), ('repeat', 'Repeat'), ('once', 'Once'), ('day', 'Day'),
 ('time_passed', 'That time has passed. Pick a later time or another day.'),
 ('only_when_plugged_in', 'Only when plugged in'), ('save_schedule', 'Save schedule'), ('delete_schedule', 'Delete schedule'),
 ('off', 'Off'), ('start_now', 'Start now'), ('lock', 'Lock'), ('edit', 'Edit'),
 ('climate_for', 'Climate for %@'), ('tap_start_now', 'Tap Start now to have the car ready on time.'),
 ('car_didnt_take_timers', "The car didn't take the timers."),
 # Alerts (step 3)
 ('alerts', 'Alerts'), ('alert_charged', 'Charging finished'), ('alert_low', 'Battery low'), ('alert_unlocked', 'Left unlocked'),
 ('alert_service', 'Service due'), ('alert_low_voltage', '12 V battery low'),
 ('confirm_charged', 'Charging finished alerts are on'), ('confirm_low', 'Battery low alerts are on'),
 ('confirm_unlocked', 'Left unlocked alerts are on'), ('confirm_service', 'Service due alerts are on'),
 ('confirm_low_voltage', '12 V battery low alerts are on'), ('this_is_how', "This is how they'll arrive."),
 ('charged', 'Charged'), ('stopped_charging_at', '%@ stopped charging at %@'),
 ('still_plugged_in', "Still plugged in. If you didn't expect it, your charger or power company may have paused it."),
 ('is_charged', '%@ is charged'), ('is_at', '%@ is at %lld %% · %@.'), ('a_or_b', '%@ or %@'),
 ('due_service', '%@ is due a service'), ('in_time', 'In %@.'), ('low_voltage_title', '%@: 12 V battery low'),
 ('low_voltage_body', 'It reads %@ V. Driving or charging the car tops it up.'), ('is_unlocked', '%@ is unlocked'),
 ('since_time', 'Since %@.'), ('should_be_charged', '%@ should be charged by now'),
 ('expected_to_finish', 'The car expected to finish at %@. Open Klar to see the battery.'),
 ('open_settings', 'Open Settings'),
 ('notifications_off_android', 'Notifications are off for Klar in Android settings.'),
 ('background_restricted', "Background use is restricted for Klar, so it can only check the car while it's open."),
 ('battery_saver_on', 'Battery Saver is on, so Android lets Klar check the car less often.'),
 # Unlock (step 3)
 ('trial_two_days_left', 'Two days left of your free trial. Subscribe to keep climate, schedules and locking.'),
 ('play_didnt_answer', "Google Play didn't answer. Check the connection and try again."),
 ('not_available_yet', "Subscriptions aren't available yet. Try again later."),
 ('no_subscription_found', 'No subscription found for this Google account.'),
 ('waiting_for_approval', "Waiting for approval. Klar unlocks as soon as it's approved."),
 ('locked_message', "Climate, locking and lights are part of Klar's subscription. Open Klar to subscribe."),
 ('subscription', 'Subscription'), ('unlock_klar', 'Unlock Klar'),
 ('feature_climate_schedules', 'Climate and schedules'), ('feature_lock_lights', 'Lock, unlock and lights'),
 ('addon_title', 'Klar is an add-on'),
 ('addon_body', "You still need your car brand's own paid plan (My Remote, Connect PLUS on newer Fiats, or Uconnect Services). Klar's subscription unlocks climate, schedules, locking, lights and the boot. Battery, range, location and alerts stay free."),
 ('subscribe', 'Subscribe'), ('restore', 'Restore'), ('terms', 'Terms'), ('privacy', 'Privacy'),
 ('yearly', 'Yearly'), ('monthly', 'Monthly'), ('a_year', 'a year'), ('a_month', 'a month'), ('saving_percent', '−%lld %%'),
 ('renews_yearly', '%@ a year. Renews automatically until you cancel in Google Play.'),
 ('renews_monthly', '%@ a month. Renews automatically until you cancel in Google Play.'),
 ('subscription_active', 'Subscription active. Thank you.'),
 ('open_on_sample', 'Open on the sample car. Unlock to use it all with your own car.'),
 ('klar_plus_pitch', 'Climate, schedules and locking'),
 ('manage', 'Manage'), ('unlock', 'Unlock'),
 # Step 4: trips, arrival estimate, settings, home cards
 ('where_to', 'Where to?'), ('where_to_a11y', "Where to? See the battery you'll arrive with"),
 ('see_percent_on_arrival', 'See % on arrival'), ('arrive_with_about', 'Arrive with about'),
 ('not_enough_charge', 'Not enough charge'), ('not_enough', 'Not enough'), ('about_percent', 'About %lld %%'),
 ('to_place', 'To %@'), ('start_trip', 'Start trip'), ('end_trip', 'End trip'), ('change_destination', 'Change destination'),
 ('search_place', 'Search for a place or address'), ('favourites', 'Favourites'), ('recent', 'Recent'), ('remove', 'Remove'),
 ('save_favourite', 'Save as favourite'), ('remove_favourite', 'Remove from favourites'), ('to_go', '%@ to go'),
 ('under_way', 'Under way'), ('under_way_car', 'Under way · %@'), ('trip_under_way', 'Trip under way'),
 ('trip', 'Trip'), ('trips', 'Trips'), ('trip_meter', 'Trip %@'), ('last_7_days', 'Last 7 days'), ('average', 'Average'),
 ('per_100_km', 'per 100 km'), ('eco_score', 'Eco score %lld'), ('copy_reply', "Copy Fiat's reply"), ('copied', 'Copied'),
 ('no_trips_shared', "Fiat doesn't share trips for this car or account."),
 ('no_trips_yet', 'No trips yet. They show up after the car has been driven.'),
 ('some_trip_details', "Some trip details didn't come through. Copy what Fiat sent and email it to hello@mikkelkoster.com, so Klar can learn to read it."),
 ('from_now', "From %lld %% now, using the car's own range. Cold, wind, hills and speed change it."),
 ('tight', "Tight: under 10 %% when you arrive. From %lld %% now, using the car's own range. Cold, wind, hills and speed change it."),
 ('runs_out', 'The battery runs out about %@ before you get there. Charge on the way.'),
 ('needs_battery_level', "Klar needs the car's battery level first. Pull down on the home screen to refresh."),
 ('needs_range', "Klar needs the car's range to work this out."),
 ('couldnt_find_place', "Couldn't find that place."),
 ('following_is_paid', "Following trips live is part of Klar's subscription."),
 ('open_in_app', 'Open in %@'),
 ('vehicle_name', 'Vehicle name'), ('plate', 'Plate'), ('distance', 'Distance'), ('kilometres', 'Kilometres'), ('miles', 'Miles'),
 ('language', 'Language'), ('account', 'Account'), ('odometer', 'Odometer'), ('next_service', 'Next service'),
 ('battery_12v', '12 V battery'), ('v_low', '%@ V · Low'), ('v_fair', '%@ V · Fair'), ('v_good', '%@ V · Good'),
 ('independent_app', 'Klar is an independent app, not affiliated with Stellantis or its brands.'),
 ('save', 'Save'), ('ok', 'OK'),
 ('controls_need', 'Controls need %@'), ('brand_plan_why', "%@'s plan, not Klar's · Why?"),
 ('brand_hasnt_switched_on', "%@ hasn't switched on remote control"),
 ('package_explainer_long', "Battery and range work without it. Climate, locking, lights and finding the car need %@, which you buy from %@ in their app. Klar can't switch it on for you, and Klar's own subscription doesn't replace it.\n\n%@\n\nAdded it? Pull down to refresh."),
 ('no_report_since', 'No report from the car since %@'), ('no_report_since_yesterday', 'No report from the car since yesterday'),
 ('numbers_old_why', 'These numbers are old · Why?'), ('car_isnt_reporting', "The car isn't reporting"),
 ('stale_explainer', "Klar shows what the car last sent to the car brand, and your car hasn't sent anything since %@.\n\nThe usual reason is that the brand's remote-control subscription has run out: My Remote, Connect PLUS on newer Fiats, or Uconnect Services. Check it in your car brand's app or account.\n\nIf it is active and the brand's app shows the same old numbers, the car's connection has dropped. Driving the car often brings it back; if not, a dealer can check it."),
 # Step 4, Android-only wording (MANUAL below)
 ('stale_a11y', "The car hasn't reported since %@. Tap to see why."),
 ('needs_position', "Klar needs the car's position first. Open Find car to update it."),
 ('no_route', "Couldn't work out a route there."),
 ('trip_intro', 'Pick a place to see the charge the car arrives with.'),
 ('about_distance', 'About %@ · %@'),
 ('approximate_note', 'Distance and time are estimated from the straight line, so the charge is approximate.'),
 ('location_off_trip', 'Location is off, so the arrival charge is from the start of the trip.'),
 ('turn_on', 'Turn on'),
 ('temperature', 'Temperature'), ('pin_row', 'PIN'),
 ('pin_change_note', "Changed your PIN in the car brand's app? Enter the new one so Klar's commands keep working."),
 ('language_note', 'Klar follows the language of your phone.'),
 ('help_support', 'Help and support'), ('version_line', 'Version %@ (%lld)'),
]
PLURALS = [('last_report_hours', 'Last report %@ · %lld hours ago'), ('n_days', '%lld days'),
           ('trial_days_left', '%lld days of free use left'),
           ('open_for_more_days', 'Everything is open for %lld more days. Subscribe to keep it.')]

def step(n, of):
    base = {l: cat['Step %d of 4' % n]['localizations'][l]['stringUnit']['value'] for l in LANGS}
    return {l: v.replace('4', str(of)) for l, v in base.items()}

# Not in the iOS catalog (Android-only wording); translated here, flagged in the commit.
MANUAL = {
 'step_1_of_2': step(1, 2), 'step_2_of_2': step(2, 2),
 'login_stays': {
   'da': 'Dit login bliver krypteret på denne telefon og sendes kun til %@. Klar har ingen egne servere.',
   'es': 'Tus datos de acceso se guardan cifrados en este teléfono y solo se envían a %@. Klar no tiene servidores propios.',
   'it': 'I tuoi dati di accesso restano cifrati su questo telefono e vanno solo a %@. Klar non ha server propri.'},
 'open_in_maps': {'da': 'Åbn i Google Maps', 'es': 'Abrir en Google Maps', 'it': 'Apri in Google Maps'},
 'back': {'da': 'Tilbage', 'es': 'Atrás', 'it': 'Indietro'},
 # Step 3: Android wording where iOS names its own settings, the App Store or CarPlay, and where
 # Klar starts a schedule itself instead of reminding (Android can run code at a set time).
 'sync_failed': {
   'da': 'Kunne ikke gemme i bilen. %@ Indtil da starter Klar klimaet fra din telefon.',
   'es': 'No se pudo guardar en el coche. %@ Hasta entonces, Klar enciende el clima desde tu teléfono.',
   'it': "Impossibile salvare nell'auto. %@ Fino ad allora Klar avvia il clima dal tuo telefono."},
 'sync_unsupported': {
   'da': 'Denne bil kan ikke gemme timere, så Klar starter klimaet fra din telefon.',
   'es': 'Este coche no puede guardar temporizadores, así que Klar enciende el clima desde tu teléfono.',
   'it': 'Questa auto non può memorizzare timer, quindi Klar avvia il clima dal tuo telefono.'},
 'sync_some': {
   'da': 'Bilen har plads til %lld. Klar starter de øvrige fra din telefon.',
   'es': 'El coche tiene sitio para %lld. Klar enciende las demás desde tu teléfono.',
   'it': "L'auto ha spazio per %lld. Klar avvia gli altri dal tuo telefono."},
 'sync_reminders': {
   'da': 'Klar starter klimaet fra din telefon.',
   'es': 'Klar enciende el clima desde tu teléfono.',
   'it': 'Klar avvia il clima dal tuo telefono.'},
 'notifications_off_android': {
   'da': 'Notifikationer er slået fra for Klar i Android-indstillinger.',
   'es': 'Las notificaciones están desactivadas para Klar en los ajustes de Android.',
   'it': 'Le notifiche sono disattivate per Klar nelle impostazioni di Android.'},
 'background_restricted': {
   'da': 'Brug i baggrunden er begrænset for Klar, så Klar kun kan tjekke bilen, mens appen er åben.',
   'es': 'El uso en segundo plano está restringido para Klar, así que solo puede consultar el coche mientras está abierta.',
   'it': "L'uso in background è limitato per Klar, quindi può controllare l'auto solo quando è aperta."},
 'battery_saver_on': {
   'da': 'Batterisparefunktion er slået til, så Android lader Klar tjekke bilen sjældnere.',
   'es': 'El ahorro de batería está activado, así que Android deja que Klar consulte el coche con menos frecuencia.',
   'it': "Il risparmio energetico è attivo, quindi Android lascia controllare l'auto a Klar meno spesso."},
 'play_didnt_answer': {
   'da': 'Google Play svarede ikke. Tjek forbindelsen og prøv igen.',
   'es': 'Google Play no respondió. Comprueba la conexión e inténtalo de nuevo.',
   'it': 'Google Play non ha risposto. Controlla la connessione e riprova.'},
 'not_available_yet': {
   'da': 'Abonnementer er ikke tilgængelige endnu. Prøv igen senere.',
   'es': 'Las suscripciones aún no están disponibles. Inténtalo más tarde.',
   'it': 'Gli abbonamenti non sono ancora disponibili. Riprova più tardi.'},
 'no_subscription_found': {
   'da': 'Intet abonnement fundet for denne Google-konto.',
   'es': 'No se encontró ninguna suscripción para esta cuenta de Google.',
   'it': 'Nessun abbonamento trovato per questo account Google.'},
 'addon_body': {
   'da': 'Du skal stadig have bilmærkets egen betalte pakke (My Remote, Connect PLUS på nyere Fiat eller Uconnect Services). Klars abonnement låser op for klima, tidsplaner, lås, lys og bagagerum. Batteri, rækkevidde, placering og advarsler er stadig gratis.',
   'es': 'Sigues necesitando el plan de pago de tu marca (My Remote, Connect PLUS en los Fiat más nuevos o Uconnect Services). La suscripción de Klar desbloquea el clima, los horarios, el cierre, las luces y el maletero. La batería, la autonomía, la ubicación y los avisos siguen siendo gratis.',
   'it': "Serve comunque il piano a pagamento del marchio (My Remote, Connect PLUS sulle Fiat più recenti o Uconnect Services). L'abbonamento di Klar sblocca clima, programmi, chiusura, luci e bagagliaio. Batteria, autonomia, posizione e avvisi restano gratis."},
 'renews_yearly': {
   'da': '%@ om året. Fornyes automatisk, indtil du opsiger i Google Play.',
   'es': '%@ al año. Se renueva automáticamente hasta que lo canceles en Google Play.',
   'it': "%@ all'anno. Si rinnova automaticamente finché non lo annulli in Google Play."},
 'renews_monthly': {
   'da': '%@ om måneden. Fornyes automatisk, indtil du opsiger i Google Play.',
   'es': '%@ al mes. Se renueva automáticamente hasta que lo canceles en Google Play.',
   'it': '%@ al mese. Si rinnova automaticamente finché non lo annulli in Google Play.'},
 'klar_plus_pitch': {'da': 'Klima, tidsplaner og låsning', 'es': 'Clima, programaciones y cierre', 'it': 'Clima, programmazioni e chiusura'},
 'stale_a11y': {
   'da': 'Bilen har ikke rapporteret siden %@. Tryk for at se hvorfor.',
   'es': 'El coche no informa desde %@. Toca para ver por qué.',
   'it': "L'auto non invia dati dal %@. Tocca per sapere perché."},
 'needs_position': {
   'da': 'Klar skal først kende bilens position. Åbn Find bil for at opdatere den.',
   'es': 'Klar necesita primero la posición del coche. Abre Buscar coche para actualizarla.',
   'it': "Klar ha bisogno prima della posizione dell'auto. Apri Trova auto per aggiornarla."},
 'no_route': {
   'da': 'Kunne ikke finde en rute dertil.',
   'es': 'No se pudo calcular una ruta hasta allí.',
   'it': 'Impossibile calcolare un percorso fin lì.'},
 'trip_intro': {
   'da': 'Vælg et sted for at se, hvor meget strøm bilen har, når den når frem.',
   'es': 'Elige un lugar para ver con cuánta carga llegará el coche.',
   'it': "Scegli un luogo per vedere con quanta carica arriverà l'auto."},
 'about_distance': {'da': 'Ca. %@ · %@', 'es': 'Unos %@ · %@', 'it': 'Circa %@ · %@'},
 'approximate_note': {
   'da': 'Afstand og tid er anslået ud fra den lige linje, så strømmen ved ankomst er omtrentlig.',
   'es': 'La distancia y el tiempo se estiman en línea recta, así que la carga es aproximada.',
   'it': 'Distanza e tempo sono stimati in linea retta, quindi la carica è approssimativa.'},
 'location_off_trip': {
   'da': 'Placering er slået fra, så strømmen ved ankomst er beregnet fra turens start.',
   'es': 'La ubicación está desactivada, así que la carga al llegar se calcula desde el inicio del viaje.',
   'it': "La posizione è disattivata, quindi la carica all'arrivo è calcolata dall'inizio del viaggio."},
 'turn_on': {'da': 'Slå til', 'es': 'Activar', 'it': 'Attiva'},
 'temperature': {'da': 'Temperatur', 'es': 'Temperatura', 'it': 'Temperatura'},
 'pin_row': {'da': 'PIN', 'es': 'PIN', 'it': 'PIN'},
 'pin_change_note': {
   'da': 'Har du skiftet PIN i bilmærkets app? Indtast den nye, så Klars kommandoer bliver ved med at virke.',
   'es': '¿Has cambiado el PIN en la app de tu marca? Introduce el nuevo para que los comandos de Klar sigan funcionando.',
   'it': "Hai cambiato il PIN nell'app del marchio? Inserisci quello nuovo perché i comandi di Klar continuino a funzionare."},
 'language_note': {
   'da': 'Klar følger telefonens sprog.',
   'es': 'Klar usa el idioma de tu teléfono.',
   'it': 'Klar usa la lingua del telefono.'},
 'help_support': {'da': 'Hjælp og support', 'es': 'Ayuda y soporte', 'it': 'Aiuto e supporto'},
 'version_line': {'da': 'Version %@ (%lld)', 'es': 'Versión %@ (%lld)', 'it': 'Versione %@ (%lld)'},
}

def conv(v):
    """Swift format → Android: positional %n$s / %n$d, %% kept; XML/aapt escaping."""
    n = [0]
    def rep(m):
        tok = m.group(0)
        if tok == '%%': return '%%'
        n[0] += 1
        m2 = re.match(r'%(\d+)\$(.*)', tok)
        if m2: return '%%%s$%s' % (m2.group(1), 'd' if m2.group(2) in ('lld', 'd', 'ld') else 's')
        return '%%%d$%s' % (n[0], 'd' if tok in ('%lld', '%d', '%ld') else 's')
    v = re.sub(r'%%|%\d+\$(?:lld|ld|d|@)|%lld|%ld|%d|%@', rep, v)
    v = v.replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')
    v = v.replace('\\', '\\\\').replace("'", "\\'").replace('"', '\\"').replace('\n', '\\n')
    if v.startswith('@') or v.startswith('?'): v = '\\' + v
    return v

def has_format(v): return bool(re.search(r'%lld|%ld|%d|%@', v))

def unit(entry, lang):
    loc = (entry or {}).get('localizations', {}).get(lang)
    return loc and loc.get('stringUnit', {}).get('value')

out = {l: [] for l in ['en'] + LANGS}
missing = []
for name, key in S:
    entry = cat.get(key)
    en = unit(entry, 'en') or key


    out['en'].append('    <string name="%s">%s</string>' % (name, conv(en)))
    for l in LANGS:
        v = (MANUAL.get(name) or {}).get(l) or unit(entry, l)
        if v is None: missing.append((name, l)); continue
        out[l].append('    <string name="%s">%s</string>' % (name, conv(v)))
for name, key in PLURALS:
    entry = cat[key]
    for l in ['en'] + LANGS:
        pl = entry['localizations'][l]['variations']['plural']
        items = ''.join('        <item quantity="%s">%s</item>\n' % (q, conv(pl[q]['stringUnit']['value'])) for q in ['one', 'other'] if q in pl)
        out[l].append('    <plurals name="%s">\n%s    </plurals>' % (name, items))
for l, lines in out.items():
    d = os.path.join(root, 'android/app/src/main/res', 'values' if l == 'en' else 'values-' + l)
    os.makedirs(d, exist_ok=True)
    head = '    <string name="app_name" translatable="false">Klar</string>\n    <string name="tagline">Car Remote</string>\n' if l == 'en' else ''
    if l != 'en': head = '    <string name="tagline">%s</string>\n' % {'da': 'Car Remote', 'es': 'Car Remote', 'it': 'Car Remote'}[l]
    open(os.path.join(d, 'strings.xml'), 'w').write(
        '<?xml version="1.0" encoding="utf-8"?>\n<!-- Generated from FiatPreheat/Resources/Localizable.xcstrings by docs/android/strings.py. -->\n<resources>\n'
        + head + '\n'.join(lines) + '\n</resources>\n')
print('missing:', missing)
