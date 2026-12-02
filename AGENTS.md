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

- `MainActivity` — Site-Liste, Suche (Filter + OK = globale Suche),
  ⚙-Einstellungen (Proxy, OVPN, externer Player, Auto-Modus), Statuszeile.
- `SiteActivity` — Kodi-Style Raster: Kategorien/Videos-Umschaltung,
  History-Stack mit Modus, Global-Suchbegriffe als Kategorie-Kacheln,
  Auto-Modus (Geo-Block → Proxy/VPN), OVPN-Remote-API.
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
- `AutoGeo` — auto_mode (off/proxy/vpn) + auto_country (any/us/de/nl/gb/fr),
  Block-Erkennung (403/451/CF/captcha), OVPN-Profil-Match, ip-api.com
  Exit-Land-Verifikation.
- `PlayerActivity` — ExoPlayer (Media3) mit 30–120s Zeit-Puffer,
  OK=Play/Pause, MediaController (D-Pad spulen), Fallback-Kette:
  ExoPlayer→externer Player (Einstellung)→WebActivity.
- `StreamResolver` — direkter mp4/m3u8-Extrakt aus Video-Seite +
  Player-iFrames (max. 3), Score-basierte Kandidatenwahl
  (Signatur-Token+, HQ−, m3u8+).
- `WebActivity` — WebView mit Ad-Redirect-Block (fremde Hauptframe-
  Domains werden abgefangen; malvertising wie „hello."-Seiten).
- `GlobalSearchActivity` — parallele Suche über alle Sites (16 Threads),
  Trefferzahlen pro Anbieter, Vorschau-Thumbnails, Suchbegriffe.
- `ApkProvider`/`AppCatalog` — APK-Download (eigener HTTP-Download mit
  Fortschritt) + kuratierte/Live-Player- & OVPN-Client-Kataloge
  (TechDoctorUK/DocSquiffy-Quellen).
- `TvCursor` — Downloader-artiger Mauszeiger: MENU-Taste schaltet ein,
  D-Pad bewegt (Halten = schneller), OK/ENTER klickt per synthetischem
  MotionEvent an der Cursor-Position (funktioniert auf Buttons, Grid-
  Kacheln UND WebView-Links). `dispatchKeyEvent`-Hook in allen
  Activities: `if (TvCursor.handleKey(this, ev)) return true;`.
- `UserStore` — SharedPreferences „cumiland": Suchbegriffe,
  Site-/Video-Favoriten, Custom-Proxies, Player-Wahl, Sites-URL.

## Konventionen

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

## Bekannte Limitationen

- OVPN: Nur EIN VPN gleichzeitig (Android-Limit) — Auto-VPN stoppt
  den eigenen Proxy-Tunnel automatisch.
- Belka-Profile brauchen auth-user-pass → einmalig Credentials in der
  OpenVPN-App (Creds: `C:\Users\haber\OpenVPN\belka-auth.txt`).
- Bunny-Shield/Cloudflare-PoW-Challenges sind für den Scraper nicht
  lösbar — IP-Reputation entscheidet (Proxy/Auto-Modus hilft).
- Free-Proxies churnen stark (~97% tot) — „X bereit" im Status ist
  der reale-tested-Stand.
