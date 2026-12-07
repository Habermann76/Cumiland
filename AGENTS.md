# Cumiland – verbindliche Arbeitsregeln für alle KI-Modelle

Android-WebView/Scraper-App für erwachsene Video-Tube-Sites auf dem
Sony-Bravia-TV (armeabi-v7a, 32-Bit-ARM, Android 12/Google TV).
Manueller Toolchain-Build (kein Gradle). Repo: Habermann76/Cumiland.

## Build & Deploy

- **Build:** `powershell -NoProfile -ExecutionPolicy Bypass -File build.ps1`
  (aapt2 → javac → d8 → APK ~4.1MB → zipalign → debug-Signatur).
  Classpath: `android.jar;app\libs\aar-x\classes;app\libs\media3-all.jar`.
  Native Libs aus `app\libs\aar-x\jni` (uncompressed), hev-socks5-tunnel.aar + media3-all.jar in d8.
- **Install:** `adb -s 192.168.8.120:5555 install -r Cumiland.apk`
- **Start:** `adb shell am start -n com.cumiland/.MainActivity`
- **UI-Inspection:** `uiautomator dump` + `input tap <x> <y>` (Bounds aus dem Dump).
- **Logs:** `adb logcat | grep Cumiland` (Tag: `Cumiland`).

## TV-Fallen (verbindlich)

- ADB droppt wenn TV schläft → `input keyevent KEYCODE_WAKEUP`,
  `settings put global stay_on_while_plugged_in 7`,
  `wifi_sleep_policy=2`.
- `adb push` scheitert bei >~300KB und Unterverzeichnissen
  („remote secure_mkdirs failed") → zippen oder Downloader-App nutzen,
  IMMER Dateigröße danach prüfen.
- `.ovpn`-Import in OpenVPN for Android nur per MediaStore-Intent
  (`content://media/external/file/<id>`, FLAG_GRANT_READ_URI_PERMISSION=0x1),
  dann `input tap 1872 48` („Profil hinzufügen").
- App nach `install -r` force-stoppen + neu starten, sonst läuft die
  alte Version weiter.

## Architektur

- `MainActivity` — Site-Liste (496 Einträge), Suche (Filter + OK =
  globale Suche), **Kat-Button** (Kategorie-Filter aus `cat`-Feld
  in sites.json, Single-Choice-Dialog mit Anzahl), ⚙-Einstellungen
  (Proxy-Tunnel, **Proxy-Dropdown `pickProxy`**: eigene zuerst,
  dann Free sortiert nach Latenz, `ProxyManager.setActive`),
  OVPN-Profil-Waehler, **Opal-Menue** (`opalPick`: Exit-Kandidaten
  via vpn-client/ovpn-client, TCP sortiert, Land-Match), externer
  Player, Auto-Modus), Statuszeile.
- `Site` — hat `cat`-Feld (5-arg-Konstruktor, alte Signaturen
  delegieren mit ""). `sites.json`-Einträge: `id/title/url/file`
  + optional `cat`. s69-*-Einträge: url =
  `https://69search.com/?s69site=<domain>`, cat = S69-Gruppe
  (14 Gruppen, z.B. „HD Porn Tubes", „4K / FHD / Premium /
  Fantasy / Family", „Live Cams Sites").
- `SiteActivity` — Kodi-Style Raster: Kategorien/Videos-Umschaltung,
  History-Stack mit Modus, Global-Suchbegriffe als Kategorie-Kacheln,
  Auto-Modus (Geo-Block → Proxy/VPN), OVPN-Remote-API.
  Seiten-Prefetch (`prefetchNext`/`appendMode`): die Folge-Seite wird
  still geholt und direkt AN die Liste angehängt (Dedupe per pageUrl),
  max. 3 Auto-Anhänge pro Kontext (`silentAppends`), danach nur noch
  manuell per „Weiter laden" (häng t ebenfalls an). Status zeigt
  „N+ Videos" solange `nextUrl` existiert. `promptSearch`: EditText +
  Dropdown-Liste (Site-Kategorien, User-Suchbegriffe, Popular-Tags);
  Langdrück auf User-Begriff löscht ihn (`UserStore.removeSearchTerm`).
- `SiteScraper` — HTML-Scraping (kein WebView), Such-Templates
  (`stpl_<url>` in SharedPreferences), Kategorie/Nav-Filter
  (Wortgrenzen! „Homemade" darf nicht blockiert werden),
  Hidden-Form-Input-Übernahme für `?s=`/`searchgate.php`-Style-Suchen.
- `ProxyManager` — Free-Proxy-Listen (proxyscrape/geonode/TheSpeedX/
  proxy-list.download), Parallel-Tests, Länder-Erkennung (ip-api.com),
  `rotateForRegion`, Custom-Proxies (DPAPI-frei in Prefs),
  Age-Gate-Durchklick (CookieManager + Accept-Link),
  `fetchText` mit Browser-Headern + www-Fallback + HTTP-Retry.
- `ProxyVpnService` + `LocalSocksRelay` — App-interner VpnService-Tunnel
  zu lokalem SOCKS5-Relay → Remote-Proxy (fetchText via Relay).
- `OvpnManager` — Remote-API von „OpenVPN for Android"
  (de.blinkt.openvpn, AIDL unter `app\src\de\blinkt\openvpn\api\`),
  prepare()/prepareVPNService(), Profile-Listen, Status-Callback.
- `AutoGeo` — auto_mode (off/proxy/vpn/opal) + auto_country
  (any/us/de/nl/gb/fr), Block-Erkennung (403/451/CF/captcha),
  OVPN-Profil-Match, ip-api.com Exit-Land-Verifikation.
- `OpalManager` — GL.iNet Opal Router (192.168.8.1) JSON-RPC-Client.
  Auth: challenge → sha256-crypt($5$, `Sha256Crypt.java`) →
  sha256("root:<crypt>:<nonce>") → sid (idle ~5min, SID_TTL 30s).
  `ensureDirect()` stoppt den eigenen Proxy-Tunnel, sonst gehen
  Router-RPCs ins VPN; `restoreTunnel()` fährt ihn wieder hoch.
  `wifi.set_config` braucht `iface_name` (NICHT `name`) + Band-Felder
  (device/hwmode/htmode/channel/txpower/random_bssid) — mit `name`
  gibt's HTTP 500. `vpn-client.set_tunnel` nimmt NUR
  {tunnel_id, enabled} oder {tunnel_id, via:{type,group_id,client_id}}.
  Passwort in Prefs „opal_pass" — NIEMALS committen.
- `SiteActivity.runAutoOpal` — Auto-Modus „opal": Tunnel wählen,
  `collectCandidates` sortiert TCP vor UDP (Freifunk blockiert UDP
  größtenteils!), dann Land-Match; pro Kandidat via setzen +
  Toggle off/on, status==1 + Exit-Land-Check, bei Scheitern
  Original-Via restaurieren. Statuszeile markiert `[TCP]`.
- `Search69Api` — Meta-Index 69search.com/api/v1 (324 Quellen, kein
  Login). Index = Quellen als Kategorien (`?s69site=`), `?sq=` =
  Suche, `/videos/stream` loest hornyhill.st-Mirrors zu signierten
  CDN-URLs auf (IP-gebunden, auf dem Geraet). API langsam (15-45s)
  -> eigene Timeouts statt fetchText. SiteActivity-Fallback:
  Scraper + Web-Scrape scheitern -> Search69 (1x pro Site,
  `s69Tried`), Label "[S69]".
- `PlayerActivity` — ExoPlayer (Media3), Kodi-artige Steuerleiste Unten:
  Symbol-Row (⏪ ◀◀ ■ ▶▶ ⏩ ↗ ☰ ✕) + SeekBar + Zeit, erscheint bei jeder
  Taste (auto-aus ~4s), vertikale Fokus-Navigation ist MANUELL
  (hnav/cnav über alle Controls — DPAD hoch/runter wird sonst als
  Lautstärke abgefangen BEVOR die Fokus-Suche läuft!).
  OK=Play/Pause NUR — kein Long-Press-EXTERNAL mehr (EXT-Button fiel
  Focus bei auto-aus → OK öffnete VLC; Fokus-Klau-Falle!).
  Fallback-Kette: Fehler → Auto-Next durch `lastResult.streams`
  (tryNextStream, alle Quellen nacheinander) → sichtbarer Fehlertext
  + ↗-Button → externer Player → WebActivity. Auto-Play: die
  BESTE Quelle (Score-sortiert) startet SOFORT ohne Dialog; ☰
  öffnet „Videoquelle waehlen" jederzeit nach. Aktionszeile 3:
  Like (FavVideo), Teilen, Playlist-Dialog + Auto-Next
  (`pl_urls`/`pl_titles` Extras aus SiteActivity), Download nach
  Android/media/com.cumiland/Movies/Cumiland.
- `StreamResolver` — direkter mp4/m3u8-Extrakt + Player-iFrames,
  `resolveAll` liefert ALLE Kandidaten. `looksPlayable`-Filter:
  preview/teaser/thumbs/sprite-Pfade, `.mp4/`-als-Verzeichnis,
  Template-URLs ({username}, favicon) = KEINE Streams (Früher wurden
  Thumbnail-Clips als „Stream" verkauft!). Scoring: signierte
  Token-URLs +, Image-Hosts (images./thumbs.) −, Video-Hosts +.
- `WebScrapeActivity` — Auto Web-Scrape (seit fd784e5): lädt Seite in
  WebView (JS/CF/Age-Gate lösen sich selbst), extrahiert per DOM-JS
  `{v:[{u,t,s}],c:[{u,t}],n}` (img-Anker=Video, /category/-artige
  Pfade=Kategorien, /out/-Redirects=Video, n=next-page). Startet
  AUTOMATISCH bei jedem Scrape-Fehler (Site/Kategorie/Suche).
  WICHTIG: stoppt eigenen Proxy-Tunnel während des Scrapes
  (toter Proxy = SSL-Fehler im WebView!) und startet ihn in
  onDestroy wieder (`restoreTunnel`).
  Extraktion ab `readyState!=='loading'` (NICHT 'complete' — Ads
  blockieren complete ewig). Kategorien-only Landing (AWM):
  steigt in bis zu MAX_DESCEND=3 Leaf-Kategorien ab
  (LEAF_CAT-Pattern, Index-Links werden übersprungen), akkumuliert
  Videos über MAX_PAGES=3 Folgeseiten (`link[rel=next]`/aria-label
  "Next page"), Dedupe per URL. Caps: 400 Videos/Seite, 200 Cats.
- `NetFilter` — Ad-/Tracker-Domainliste (~100 Hosts: Google-Ads,
  Ad-Exchanges, Adult-Popup-Netzwerke, Tracker). Block-Antwort via
  `blockedResponse(url)`: TYPGERECHTE Stubs statt leerem Body —
  .js → `window.canRunAds=true`, Bilder → 1x1-GIF, .css → leer,
  sonst text/plain. Grund: Anti-Adblock-Bait (Script-Fehler,
  Bild-Dimensionen, canRunAds-Flag) darf nicht anschlagen —
  leere Responses wurden als „Ad Blocker detected" erkannt.
- `WebActivity` — WebView mit Ad-Redirect-Block (fremde Hauptframe-
  Domains werden abgefangen; malvertising wie „hello."-Seiten),
  AUSNAHME `/out/`-Redirects (AWM): outJumpsLeft=3 erlaubte
  Host-Wechsel (out -> fhte.com -> faphouse.com), danach gilt
  Ad-Block auf dem Ziel-Host. PLAYER-Bridge (schwebender ▶-Button
  bei video-Quellen → Auswahl → PlayerActivity), TvCursor
  (MENU/Farbtasten, Edge-Scroll per JS, Hover-dann-Klick).
  Cookie-/Age-Wall-Auto-Akzept (`__cumilandCookies`, erste 60s
  nach pageFinished): klickt per JS Buttons mit Accept-Text/
  Accept-IDs — nötig weil Banner `pointer-events:none` haben
  kann (Maus-Klick unmöglich!) und OK-Klick unzuverlässig ist.
- `XMediaApi` — XMedia-API (xmedia-api.ddns.me, Inside4ndroid):
  `/api/categories` (68 Tags), `/api/<eporner|xhamster>/search/<q>
  ?page=N` (30/Seite, Pagination via `page=`), `/api/<prov>/details
  /<id>` → `sources[]` mit Quality-Labels (eporner MP4, xhamster
  HLS bis 2160p). Stream-URLs IP-gebunden/zeitlich begrenzt →
  Aufloesung auf dem Gerät. `?xm=<prov>`-Pseudo-Sites in
  sites.json (Einträge „XMedia: Eporner/xHamster", cat „XMedia
  API"); `SiteScraper` routet `?cat=`/`?q=`/`page=` darauf.
  `StreamResolver` merged `XMediaApi.streams()` für
  eporner.com/xhamster.com-Seiten (resolve + resolveAll).
  FALLEN: `/categories` ohne `/api`-Prefix = 404 (Endpoint ist
  `/api/categories`!); API-Call hat Direkt-Fetch + pm.fetchText-
  Fallback (VPN-Tunnel kann Direktweg kappen).
- `GlobalSearchActivity` — parallele Suche über alle Sites (16 Threads),
  Trefferzahlen pro Anbieter, Vorschau-Thumbnails, Suchbegriffe.
  Seiten-Prefetch: nach dem Rendern lädt ein 6-Thread-Pool die
  Folge-Seite jeder Treffer-Site (`SiteHit.next`); „mehr laden >>"
  pro Anbieter zeigt erst den Rest der Seite (12er-Schritte), dann
  die gecachte Folge-Seite, Lookahead-Kette via `prefetchHit` —
  nie mehr als 1 Seite pro Site gleichzeitig.
- `ApkProvider`/`AppCatalog` — APK-Download (eigener HTTP-Download mit
  Fortschritt) + kuratierte/Live-Player- & OVPN-Client-Kataloge
  (TechDoctorUK/DocSquiffy-Quellen).
- `DonateDialog` — Ko-fi-Spenden-Dialog (ko-fi.com/Habermann76, QR via
  api.qrserver.com im SysPilot-Stil): bei JEDEM Start nach ~2s, bleibt
  bis weggeklickt (kein Auto-Dismiss), per „Spaeter"/BACK schliessbar;
  wiederholbar ueber Einstellungen →
  „Spenden / Ueber". TV-Falle: ScrollView braucht FESTE Hoehe
  (~36% Screen), sonst wachsen Dialog+Buttons ueber den Screen und
  die Button-Leiste wird abgeschnitten (kam so!).
- `TvCursor` — Downloader-artiger Mauszeiger: MENU-Taste schaltet ein,
  D-Pad bewegt (Halten = schneller), OK/ENTER klickt per synthetischem
  MotionEvent an der Cursor-Position (funktioniert auf Buttons, Grid-
  Kacheln UND WebView-Links). `dispatchKeyEvent`-Hook in allen
  Activities: `if (TvCursor.handleKey(this, ev)) return true;`.
- `UserStore` — SharedPreferences „cumiland": Suchbegriffe,
  Site-/Video-Favoriten, Custom-Proxies, Player-Wahl, Sites-URL.

## Konventionen

- **Fehlerklassen-generisch lösen (verbindlich):** Nach jedem Bugfix
  prüfen, ob dieselbe Fehlerklasse auch an ANDEREN Stellen auftritt
  (andere Sites, andere Activities, analoger Code-Pfad) und dort
  ebenfalls generisch lösen — nicht nur die eine gemeldete Stelle
  flicken. Beispiele aus der Praxis: readyState-'complete'-Warte
  betraf ALLE Web-Scrapes; /out/-Redirect-Block betraf ALLE AWM-
  Videos; Cookie-Wall ohne Klick traf ALLE Faphouse-Seiten.
- Java 8-kompatibler Code, kein Lambdas über Android-API-Grenzen;
  UI-Arbeit nur auf dem Main-Thread (`Handler ui`), Netzwerk/IO in
  eigenen Threads.
- AIDL-Generierung: `aidl.exe -I app\src -I android-sdk\platforms\android-34
  -o out\aidlgen <file.aidl>`; generierte .java nach
  `app\src\de\blinkt\openvpn\api\` kopieren.
- Deutsch in UI-Texten und Kommentaren (Code-Style: kompakt,
  keine überflüssigen Kommentare).
- Fokus-Styling für TV: explizite `OnFocusChangeListener` mit oranger
  Rahmen/Hintergrund — der System-Selector allein ist zu schwach.
- GridView IMMER `getViewTypeCount()=2` + `getItemViewType()` wenn
  Kategorien und Videos denselben Adapter teilen (sonst
  ClassCastException-Crash beim Recyceln → App-Neustart = „springt
  zum Hauptbildschirm").
- Bei Remote-Navigation: OK/Enter im Suchfeld = Aktion, nicht nur
  Tastatur — `inputType` single-line + `IME_ACTION_SEARCH` setzen,
  sonst frisst ENTER den Umbruch (MultiLine-Falle, passierte bei
  MainActivity-Suchfeld).

## Entwicklungsstand (Stand 2026-12-07, v0.1.7)

**Search69 (69search.com/api/v1) — Meta-Index, 324 Quellen:**
- `/api/v1/sites` → `{groups:{name:[{website,logo}]}}` (14 Gruppen);
  `/sites/videos?website=<domain>` → flacher Video-Index;
  `/search?q=` → globale Suche; `/videos/stream?url=<hornyhill.st/
  video/...>` → signierte CDN-URLs (ahcdn.com, IP-gebunden →
  Auflösung MUSS auf dem Gerät laufen).
- **Kein Login** für Suche/Index/Streams. API-Latenz 15–45s
  (serverseitiges Scraping) → `Search69Api.get()` mit eigenen
  Timeouts (15s connect/120s read), NICHT `pm.fetchText` (20s zu
  knapp). `website`-Param ist case-insensitive, lowercase ok.
- ** hornyhill.st ist http-only** (https timed out); Thumbs der
  Quellen-CDNs (z.B. theyarehuge.com) liefern **403 sobald ein
  Referer-Header kommt** → `SiteActivity.fetchThumb` retry't
  automatisch OHNE Referer.
- Einbindung: `SiteScraper`-Special-Case für `69search.com`-URLs
  (`?sq=` Suche, `?s69site=` Quellen-Index, sonst `/sites`-Gruppen
  als Kategorien). `sites.json`: 275 `s69-*`-Einträge + `cat`-Feld
  (325 Einträge kategorisiert, Rest „ohne Kategorie" = uncategorized).
- `GlobalSearchActivity` + `SiteStatusCheck` überspringen
  `s69site=`-Wrapper (sonst 275 identische API-Calls).
- Fallback-Kette in `SiteActivity`: HTML-Scraper → Auto Web-Scrape
  → `trySearch69Fallback` (1×/Site, `s69Tried`, Label `[S69]`)
  → Auto-Modus → WebView-Angebot.

**496 Sites in sites.json** (221 Basis + 275 s69-*), alphabetisch
nach Titel, `Kat`-Button filtert per `cat` (Single-Choice-Dialog).
Suche per `?sq=`/`?s69site=` in SiteScraper, `stpl_`-Templates
unverändert.

**Opal-Router (GL.iNet, 192.168.8.1, Firmware 4.x):**
- Login + Tunnel-Steuerung + WiFi-Config laufen produktiv.
- **Netz-Realität (Freifunk myk, Node-Auswahl beachten):** UDP-VPN
  (BelkaVPN, 63 OVPN-Clients alle UDP) wird im Freifunk meist
  gedrosselt/geblockt → nur **TCP-OpenVPN** funktioniert stabil
  (aktuell Proton `proton-nl-165-tcp443`, proto=tcp, Port 443/7770,
  Exit NL). BelkaVPN war mit MTU-Fix stabil, aber nicht im Freifunk.
- User plant FastestVPN-Lifetime-Abo → danach BelkaVPN-Gruppe
  entfernen. Bis dahin: App bevorzugt TCP-Kandidaten automatisch.
- WiFi umbenannt: `Peilwagen2,4g` / `Peilwagen5g`, Passwort geändert
  (Wert NICHT in Repo-Doku — User-Regel: keine Passwörter auf GitHub).
- Bekannte RPC-Fallen: `wifi.set_config` braucht `iface_name`;
  `vpn-client.set_tunnel` nur mit `enabled` oder `via`-Objekt,
  kein voller Tunnel; `internet.get_status` existiert nicht
  (Method not found — WAN-Status über anderen Call).

**220-Site-Sweep (sweep.py, Results in sweep_results.json /
site-status.json / sweep_report.py):**
- ✅ 126 ok · ⛔ 5 geo (85po, SpankBang, XTapes, AllPornStream,
  AmatuerTV) · 🔒 0 login · 💥 55 broken · ∅ 7 empty
- Site-Liste zeigt Marker: `[GEO]`, `[LEER]`, `[DOWN]` (UserStore
  lernt bei jedem Scrape mit).
- Playback: ~36 direkte Streams, Rest via WebView-Fallback.

## Funktionierende Methoden (bewährt — wiederverwenden!)

- **CF/JS-Schutz** → Auto Web-Scrape (WebView rendert, DOM-Extraktion).
  Die private IP passiert CF — deshalb stoppt WebScrape den Proxy-
  Tunnel. Umgekehrt: für Geo-Blocks Auto-Modus (Proxy/VPN).
- **Video-Seiten ohne Direkt-Stream** → StreamResolver.resolveAll;
  Auto-Play startet die beste Quelle sofort (kein Dialog), ☰ =
  Nachwahl, IO-Fehler → tryNextStream (nächste Quelle automatisch),
  Player-iFrames als Fallback.
- **Signierte Stream-APIs** → Muster Eporner (`EP.video.player.hash`
  base16→base36 in `/xhr/video/<vid>`) und Search69
  (`/videos/stream?url=`) funktionieren; Signaturen sind IP-gebunden
  → IMMER auf dem Gerät auflösen, nie serverseitig cachen.
- **Search69-API** → Meta-Fallback für jede Site (`siteVideos`/
  `search`), liefert abspielbare hornyhill.st-Mirrors;
  `/videos/stream` → ahcdn.com-MP4s. Langsam (15–45s) → Fallback,
  nicht primär.
- **Alters-Gates/Captcha** → WebView öffnet sich selbst (Bunny-Shield
  löst sich im WebView), PLAYER-Bridge findet video-Quellen.
- **AWM-Netz** → Web-Scrape liefert Kategorien; Videos sind `/out/`-
  Redirects zu externen Tubes → WebView-Fallback spielt dort ab.
- **Thumbnail-Clips als „Stream"** → IMMER `looksPlayable`-Filter
  (preview/thumbs/sprite/`.mp4/`-Dir) — sonst spielt der Player
  10-Sekunden-Vorschau statt Video.
- **Thumbnail-403** → manche CDNs blocken Referer komplett →
  `fetchThumb` mit Referer, Retry OHNE (generisch, alle Sites).
- **„Ad Blocker detected"-Walls** → `NetFilter.blockedResponse`
  liefert typgerechte Stubs (JS canRunAds, 1x1-GIF, leeres CSS),
  nie leeres text/plain — Bait-Checks schlagen nicht an.
- **„Player needs https" / Secure-Context-Pages** →
  `SiteScraper.preferHttps` upgraded http→https; WebActivity +
  WebScrapeActivity laden zuerst https und fallen bei
  Hauptframe-Fehler EINMAL auf das http-Original zurück
  (`fallbackUrl`/`scrapeFallback`). Generisch für ALLE Sites —
  nie fest auf eine Domain verdrahten.
- **AVIF-Thumbnails** → Search69-CDNs liefern AVIF unter .jpg
  (kein Decoder auf dem Gerät). `AvifThumbs` erkennt per
  Magic-Bytes, Zellen bekommen `PassWebView` (object-fit:cover,
  Touch-Passthrough — sonst frisst die WebView alle Klicks!).
- **Lazy-Load-Thumbs** → img-Attribute nach Priorität wählen
  (data-src > data-original > … > src), Platzhalter-URLs
  (lightbox-blank/spacer/pixel) + UI-Titel (Qualitäts-Chips wie
  „1080p", Site-Logo) in `extractVideo` verwerfen.

## Baustellen / Offene Punkte

- **~55 broken Sites** (Sweep-Basis): ~30× AWM (per Web-Scrape teils
  nutzbar, aber Videos nur extern), JS-Cam-Sites (BongaCams/Stripchat —
  Login/Abo), Debrid-only (Noodlemagazine, SeaPorn), tote Domains,
  Diagnose-Einträge (IP-TEST/PROXY-CHECK). **Search69-Fallback fängt
  einen Teil davon ab** (s69Tried, Label [S69]) — Rest ist zu prüfen,
  ob die Domain in deren 324er-Index ist.
- **Geo-Sites**: Auto-Modus (Proxy/VPN/Opal) vorhanden, aber OVPN-API-
  Freigabe im OpenVPN-Dialog muss einmalig bestätigt werden;
  Belka-Profile brauchen Credentials (`C:\Users\haber\OpenVPN\belka-auth.txt`).
- **AWM `/out/`-Videos**: Redirect-Kette out → fhte.com →
  **faphouse.com** (AWM = Faphouse-Netz!). WebView spielt die
  Faphouse-Seite; Cookie-Wall wird auto-akzeptiert, „Video ansehen"/
  Player ggf. per Maus-Klick. Kein direkter Stream (SPA-Quellen
  via API, nicht im statischen HTML).
- **Globale Suche**: HTTP-only (kein Web-Scrape — zu langsam);
  pro-Site-Suche nutzt Auto Web-Scrape + Search69-Fallback.
  s69site-Wrapper sind aus der globalen Suche ausgenommen.
- **Search69-Abhängigkeit**: Fremd-API, 15–45s Latenz, unklarer
  Preis-/Auth-Fahrplan (App-Config-Endpunkte verlangen Guardian-Key)
  → nie als einzige Quelle bauen, immer Fallback hinter Direkt-
  Scraping.Indices können sich ändern → `s69Tried` pro Session.
- **Kategorien**: `cat` nur auf Site-Ebene (sites.json); Video-
  level Sortierung (Tags/Cast aus S69-API) ist NICHT implementiert.
- **Player-Steuerung**: Fokus-Navigation manuell verdrahtet —
  neue Controls müssen in die hnav/cnav-Liste aufgenommen werden.
- **Sweep-Artefakte** im Repo-Root (sweep.py, sweep_results.json,
  sweep_all.json, out/) — teils gitignored, bei Bedarf aufräumen.

## Bekannte Limitationen

- OVPN: Nur EIN VPN gleichzeitig (Android-Limit) — Auto-VPN stoppt
  den eigenen Proxy-Tunnel automatisch; WebScrapeActivity macht
  dasselbe für den eigenen Tunnel und stellt ihn danach wieder her.
- Belka-Profile brauchen auth-user-pass → einmalig Credentials in der
  OpenVPN-App (Creds: `C:\Users\haber\OpenVPN\belka-auth.txt`).
- Bunny-Shield/Cloudflare-PoW-Challenges: für HTTP-Scraper nicht
  lösbar — Web-Scrape (WebView) oder IP-Reputation (Auto-Modus).
- Free-Proxies churnen stark (~97% tot) — „X bereit" im Status ist
  der reale-tested-Stand.
- Search69-API: kann jederzeit serverseitig abschalten/paid werden
  (Guardian-Key-Auth existiert bereits für App-Endpoints) → Feature
  muss degradierbar bleiben (Fallback-Kette fängt's ab).
- TV-/data-Speicher: `/data` war 97% voll → `adb shell pm
  trim-caches 2000000000` vor `install -r` wenn Install mit
  „No room on allowed volumes" fehlschlägt.
- `UpdateChecker`/`UpdateProvider` — Self-Update via GitHub-Releases:
  Check beim App-Start (5s, einmalig pro Prozess, nur Dialog bei
  neuem Tag) + Einstellungen → „Update pruefen ...". APK-Download in
  cacheDir, Install via eigenem ContentProvider + REQUEST_INSTALL_PACKAGES
  (war schon im Manifest); fehlt Unknown-Sources → Settings-Intent.
