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
]
PLURALS = [('last_report_hours', 'Last report %@ · %lld hours ago')]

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
}

def conv(v):
    """Swift format → Android: positional %n$s / %n$d, %% kept; XML/aapt escaping."""
    n = [0]
    def rep(m):
        tok = m.group(0)
        if tok == '%%': return '%%'
        n[0] += 1
        return '%%%d$%s' % (n[0], 'd' if tok in ('%lld', '%d', '%ld') else 's')
    v = re.sub(r'%%|%lld|%ld|%d|%@', rep, v)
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
