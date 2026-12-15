# Hvilke biler understøtter Klar? Analyse og brief til Muse

Dato: 15. dec 2026. Kilder: Klars egen kode (`UconnectConfig.swift`), README'erne og testdiskussionen i hass-uconnect/py-uconnect, og andreadegiovine/homeassistant-stellantis-vehicles. Det er open source-projekter, der taler med samme skyer som Klar, og brugerrapporter fra deres fællesskab. Det er ikke Stellantis' egne oplysninger, og der findes ingen officiel modelliste.

## 1. Kort svar

Klar virker med biler, der bruger **Uconnect-skyen** (appen hedder Fiat, Jeep, Alfa Romeo, Maserati, Chrysler, Dodge eller Ram). Det er ikke "alle Stellantis-elbiler". Peugeot, Citroën, DS, Opel/Vauxhall og Leapmotor bruger andre skyer, og de nyeste biler med "2.0-apps" er et tredje spor.

Vi har selv kun set det virke på en Fiat 500e (2022). Alt andet nedenfor er andres rapporter om samme API.

## 2. Tre niveauer

### A. Rapporteret at virke (Uconnect-skyen, det Klar taler med)

| Bil | Region | Bemærkning fra rapporterne |
|---|---|---|
| Fiat 500e (2022-23) | EU | Virker. Vores egen testbil. |
| Abarth 500e (2024) | EU | Virker. Logger ind med Fiat-kontoen. **Bekræftet i Klar** af en italiensk kunde (Abarth 500e Turismo, dec 2026). |
| Fiat 600e (2024) | EU | Virker. |
| Jeep Avenger (2023) | EU | Virker, men én bruger fik ikke klima og lys til at virke. |
| Jeep Compass 4xe (2022-23) | EU | Virker. Mangler dørlås, bagklap og klima hos en bruger. |
| Alfa Romeo Tonale (MY24), Giulia, Stelvio | EU | Virker. |
| Lancia Ypsilon Electric (2026) | EU | Virker via Jeep-login. Dørlås og lås-status virkede ikke. |
| Fiat Ducato (2021) | EU | Virker (rapporteret). |
| Jeep Wrangler 4xe, Wagoneer | US | Virker. Wagoneer uden live-status. |
| Dodge Charger Daytona EV (2024) | US | Virker. Lås-indikator virker ikke. |
| Chrysler Pacifica Hybrid (2023-24) | US | Virker via SiriusXM Guardian-konto (kun US-serveren). |
| Dodge Ram | US | Virker. |

### B. Usikkert eller blandet

- **Maserati:** står som "ukendt" i testtabellen. Vi har loginopsætning, men ingen bekræftelse.
- **Ram 2026 (US):** rapporteret ikke-virkende.
- **Jeep Gladiator 2021, Grand Cherokee 2021 (Canada):** loginfejl eller ingen data.
- **Fiat 500 (2021, EU):** data frøs efter en tid. Vedligeholderen mener, at det oftest er et udløbet abonnement hos bilmærket.
- **Ældre biler uden Uconnect-modem** er ikke dækket overhovedet.

### C. Virker ikke i dag

- **"2.0-apps"-biler (ny Stellantis-sky):** fx Jeep Compass PHEV 2026 i EU. Ingen data hos hverken Fiat- eller Jeep-login. Kendt problem hos de andre projekter, ikke løst.
- **Peugeot, Citroën, DS, Opel, Vauxhall:** helt anden sky og login. Klar kan ikke tale med dem.
- **Leapmotor:** egen sky. Kræver en delt konto og et certifikat. Ikke realistisk.

## 3. Hvad er svært ved Peugeot/Citroën/DS/Opel (det store spørgsmål)

- Login er en OAuth-kode fra brandets app, og kommandoer kræver en SMS-engangskode plus app-PIN. Det er et dårligt flow i en app, hvor brugeren ikke har nogen server.
- Stellantis' officielle API er kun for flåde- og B2B-partnere. Alt andet er uofficielt og er knækket før efter ændringer (bl.a. login-fejl og Opel-konti).
- Vækning af bilen kan dræne 12V-batteriet, hvis den ikke har kørt.
- Fordel: markedet er stort, og forhåndsopvarmning findes (fx Opel Grandland Electric).

Min vurdering: det er et selvstændigt projekt på størrelse med en ny app. Kun værd at starte efter en efterspørgselstest i grupperne (se spørgsmål i sektion 6).

## 4. Hurtige gevinster i Klar (valgfrit, ikke lavet)

1. **Abarth og Lancia som valgbare mærker.** De virker allerede med Fiat- og Jeep-login, men en Lancia-ejer finder ikke sit mærke i dag. Kræver test, så det er ikke en ren tekstrettelse.
2. **Tekster:** undgå "Stellantis" i markedsføring (se brief). App Store-teksten nævner kun de syv mærker og er korrekt.
3. **Fejlbesked** der siger, at nyere biler med en ny version af mærkets app endnu ikke virker, så folk ikke tror, de har lavet en fejl.

## 5. Brief til Muse (opslag i Facebook-grupper)

**Mål:** få de rigtige ejere til at hente Klar, og undgå, at forkerte biler giver dårlige anmeldelser.

**Må siges:**
- Klar er til biler med Fiat-, Jeep-, Alfa Romeo-, Maserati-, Chrysler-, Dodge- og Ram-appen.
- Navngiv modeller, der er rapporteret virkende: Fiat 500e, 600e, Abarth 500e, Jeep Avenger, Jeep Compass 4xe, Alfa Romeo Tonale.
- Tommelfingerregel: "Hvis du kan logge ind i mærkets egen app og se din bil, kan Klar sandsynligvis også."
- Man skal stadig have bilmærkets egen plan (My Remote / Uconnect Services) til klima, lås og lys. Klar er et tillæg. Batteri, rækkevidde og placering er gratis.
- 14 dages gratis prøve, ingen konto hos os, ingen servere. Login ligger kun på iPhonen.
- Sig, at det er en uafhængig app, ikke fra bilmærket.

**Må ikke siges:**
- "Til alle Stellantis-biler" eller "til Peugeot/Citroën/Opel/DS".
- At alle funktioner virker på alle modeller. Nogle biler mangler fx dørlås eller klima.
- At Klar styrer hjemmeladeren (Zaptec o.l.). Den styres i sin egen app. Klar kan kun sende bilen en "oplad nu"-kommando.
- At lås-status altid er live. Det er seneste rapport fra bilen.

**Svar-skabeloner:**
- *"Virker den til min Peugeot/Opel/Citroën?"* → "Desværre ikke endnu. Klar taler med Fiat/Jeep/Alfa-skyen, og Peugeot, Citroën og Opel bruger en anden. Skriv gerne, hvis du vil have den, så kan vi se, hvor mange der er interesserede."
- *"Virker den til min nye Jeep Compass/2026-model?"* → "De allernyeste biler med mærkets nye app-generation kan vi ikke se endnu. Tjek om din bil har den gamle Jeep-app. Skriv gerne model og år."
- *"Hvad kræver den?"* → bilmærkets egen plan + login til mærkets app + PIN.
- *Mangler en funktion på ens bil* → "Det varierer fra model til model. Fortæl model og år, så noterer vi det."

**Tone:** hjælpsom, ikke salgsagtig. Svar i gruppernes sprog. Ingen priser i grupper, der forbyder reklame. Henvis til App Store-linket: https://apps.apple.com/dk/app/klar-car-remote/id6824203026

**Saml feedback:** bed ejere om model, år, land og hvad der virkede, så vi kan udvide listen ovenfor.

## 6. Beslutninger til dig

1. Vil du, at jeg tilføjer **Abarth og Lancia** som mærker (kræver test)?
2. Skal Muse **måle interessen for Peugeot/Citroën/Opel** i grupperne, før vi overvejer et PSA-spor?
3. Skal jeg lave Facebook-visualerne om, så de ikke siger "Stellantis" (forslag: "Fiat, Jeep, Alfa Romeo og flere")?
