# Cumiland

Android-App: WebView-basierter Browser fuer die **169 Sites** der
[Kodi-Addon Cumination](https://github.com/dobbelina/repository.dobbelina)
(`plugin.video.cumination`), plus integrierte **Proxy-Rotation** fuer
Geo-Blockades. Fernbedienungs-tauglich (D-Pad-Navigation).

> **Nur fuer Erwachsene (18+).** Die App oeffnet beim ersten Start einen
> Alters-Dialog. Inhalte werden von Drittseiten geladen - Cumiland
> scrape/bündelt keine Videos selbst.

> *„Jeder, der die Sünde tut, ist ein Knecht der Sünde."*
> — Johannesevangelium 8,34 · Motto der App (und darauf basierender
> Videotitel)

## Features

- **220 Eintraege**: 169 Sites aus Cumination + 49 AWM-Netzwerk-UnterSites
  (`awmnet.py`-Aggregator, via `extract_sites.py`) + IP-TEST/PROXY-CHECK.
  Liste + Suche, D-Pad-tauglich.
- **Kodi-artige Site-Ansicht** (`SiteActivity` + `SiteScraper`): generischer
  HTML-Scraper extrahiert Kategorien und Video-Eintraege (Titel, URL,
  Thumbnail - lazy-loader-sicher: data-src/data-webp vor src, data:-
  Platzhalter werden uebersprungen, `<a title>` priorisiert).
  Grid-UI mit 3 Spalten, Daumen-Vorschau (Memory+Disk-Cache),
  Kategorien-Videos-Umschalter, Pagination ("Weiter"), Back-Stack.
  WebView oeffnet sich nur noch zum Abspielen - keine ANRs mehr beim
  Bloedern durch schwere Sites.
- **Globale Suchbegriffe** (Button "Suchen" in der Site-Liste): eigene
  Begriffe einmal eingeben (eine Zeile pro Begriff) - erscheinen auf
  JEDER Site als goldene "SUCHE: ..."-Kachel im Kategorien-Raster.
  Die Site-Suche nutzt ein automatisch erkanntes `<form>`-Template
  ({q}-Platzhalter) oder Fallback-Patterns (?s=, /search/, ?q=).
  Jeder ueber den "Suche"-Button getätigte Begriff wird automatisch
  global gespeichert.
- **Favoriten** (wie bei Cumination):
  - Sites: "Fav"-Button in der Site-Ansicht
  - Videos: Lang-Druck (OK-Taste halten) auf ein Video im Raster
  - Favoriten erscheinen mit "[FAV]"/"[FAV-VIDEO]"-Präfix oben in
    der Site-Liste und öffnen direkt die Site bzw. den Player.
- **Eigene Site-Liste ohne Rebuild**: Button "URL" → JSON-URL eintragen
  (z.B. GitHub Raw, eigener Server). Format = Array aus
  `{"id","title","url"}`. Fetch + Cache unter `filesDir/sites-remote.json`;
  bei Fehler/Offline bleibt die Cache- bzw. Standardliste aktiv.
  Leeres Feld = eingebaute 171er-Liste (169 Sites + IP-TEST/PROXY-CHECK).
- **WebView-Player**: HTML5-Video, Desktop-User-Agent, Zoom, Zurueck-Navigation
- **In-App Proxy-Rotation**:
  - Laedt Free-Proxy-Listen (proxyscrape + geonode + TheSpeedX +
    proxy-list.download, socks5 + http)
  - Testet ~500 Kandidaten parallel (CONNECT-Test auf gstatic/generate_204)
  - Behaelt die 40 schnellsten funktionierenden
  - Auto-Rotation alle 10 min + manuell per "Wechseln"-Button
  - Fehler-Proxies werden nach 3Fails ausgemustert
- **Eigene/bezahlte Proxies** (Button "Proxy+"): eine Zeile pro Proxy,
  Formate `socks5://[user:pass@]host:port`, `http://host:port`,
  `host:port:user:pass`. SOCKS5-User/Pass-Auth (RFC1929) und HTTP
  `Proxy-Authorization: Basic` werden unterstuetzt. Eigene Proxies
  haben Vorrang vor Free-Listen und werden nie durch Churn entfernt.
- **Geo-Block-Auto-Fix**: Exit-Laender der Proxies werden per
  ip-api.com durch den Proxy ermittelt (gecacht). Sites koennen in
  sites.json ein `"region":"US"`-Feld tragen; WebView erkennt
  HTTP 401/403/451 auf Main-Frame → `rotateForRegion()` + Auto-Reload.
  Zusaetzlich lernt die App pro Host die zuletzt funktionierende
  Proxy-Region (`host_country_map`).
- **VPN-Tunnel pro App**: `VpnService` + [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel)
  (native tun2socks). hev → lokales SOCKS5-Relay (127.0.0.1) → Remote-Proxy
  (socks5/http CONNECT). Upstream-Sockets werden per `protect()` aus dem
  Tunnel genommen. `addAllowedApplication` → nur Cumiland-Traffic wird
  getunnelt, nicht das ganze Geraet.
- **DNS**: hev `mapdns` (Fake-IP 100.64.0.0/10, Resolver 198.18.0.2) loest
  Domains remote ueber den Proxy auf - noetig weil SOCKS5-UDP auf free
  Proxies nicht verfuegbar ist.

## Build

Voraussetzung: JDK 17, Android SDK (cmdline-tools; platform android-34,
build-tools 34.0.0, platform-tools). Das Repo-SDK liegt unter
`android-sdk/` (gitignored - selbst installieren oder vorhanden lassen).

```powershell
powershell -ExecutionPolicy Bypass -File build.ps1
# -> Cumiland.apk (signiert mit Debug-Keystore in out/)
```

Die Toolchain ist komplett manuell (aapt2 → javac → d8 → zipalign →
apksigner), kein Gradle noetig. Die `hev-socks5-tunnel.aar` (v2.20.0)
liegt in `app/libs/` und wird von `build.ps1` nach `app/libs/aar-x/`
entpackt (Klassen + `lib/<abi>/libhev-socks5-tunnel.so`).

## Architektur

```
WebView (Cumiland, erlaubte App)
   │  TCP/UDP via TUN (198.18.0.1, DNS 198.18.0.2)
   ▼
hev-socks5-tunnel (native, TProxyService)
   │  SOCKS5 → 127.0.0.1:<relayPort>
   ▼
LocalSocksRelay (Java, SOCKS5-Server)
   │  CONNECT host:port
   ▼
Remote-Proxy (socks5 oder http CONNECT, per protect() direkt)
   │
   ▼
Ziel-Seite
```

`ProxyVpnService` implementiert `LocalSocksRelay.UpstreamConnector`:
pro Verbindung werden bis zu 4 Proxies aus der aktiven Liste versucht
(aktiver zuerst), Fehlschlaege rotieren den aktiven Proxy.

## Bekannte Grenzen

- **Free-Proxies sind unzuverlaessig**: gemessen ~1-3% der Kandidaten sind
  live, und sie churnen staendig (Test auf Bravia: 3 "funktionierende"
  Proxies waren Minuten spaeter alle tot - von extern verifiziert).
  Die App testet ~500 Kandidaten, behaelt die 40 schnellsten und rotiert
  bei Fehlern/manuell/10min. Erwartung: Proxy-Modus ist Glueckssache,
  kein Ersatz fuer einen echten VPN-Tunnel.
- **Geräte-Falle ( Sony Bravia / Android 12 )**: `VpnService.protect()`
  liefert dort `false` → Upstream-Sockets liefen in den eigenen Tunnel
  (Endlosschleife). Fix: `Network.bindSocket()` auf das vor dem
  `establish()` gemerkte aktive Netz (WLAN). Auf anderen Geraeten ggf.
  pruefen - `openVia()` loggt protect()-Fehlschlaege nach logcat.
- **Thread-Limit**: Relay nutzt begrenzten Pool (32 Conns, 512KB Stack) -
  unbounded thread-per-conn crashte mit `pthread_create EAGAIN`.
- **UDP/QUIC**: Free-SOCKS5-Proxies unterstuetzen meist keinen UDP-ASSOCIATE;
  hev versucht es, scheitert, Browser fallen auf TCP/443 zurueck.
- **Private DNS**: Androids OpportTunistic-DoT versucht `198.18.0.2:853`
  (mapdns-Addr) und schlägt fehl - harmlos, Fallback auf :53 funktioniert.
- **Fetch-Waehrend-VPN**: Proxy-Listen/-Tests laufen nur bei VPN aus -
  App-Sockets waeren sonst durch den eigenen Tunnel gefaehrdet.
- minSdk 26, targetSdk 34. `addAllowedApplication` nur API 29+; darunter
  wird alles getunnelt (Fallback).

## Spenden / Donate

Cumiland ist **Donationware** - Alpha-Status, die Arbeit geht weiter.
Gebaut in der Freizeit zwischen Kaffee, Zigaretten und L-Theanin.

> Kleiner Nebenbei-Beitrag zur "sanften Handentspannung" - und gegen
> den Mythos, man muesse 5x pro Woche "abspritzen", um Hoden- oder
> Prostatakrebs vorzubeugen. Nicht noetig. Lieber an diesem Projekt
> basteln.

**[![Ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/Habermann76)**

![Ko-fi QR Code](assets/kofi-qr.png)

Freiwillig, kein Abo-Zwang: Kaffee, einSnack oder ein gruenes Haerchen
- beides hilft, die naechste Version zu finanzieren. Danke!

## Danksagung

- Site-Liste + Idee: [dobbelina/repository.dobbelina](https://github.com/dobbelina/repository.dobbelina)
  (Cumination, GPLv3 - die extrahierten Metadaten (Name/Titel/URL) stammen
  aus dessen `AdultSite(...)`-Definitionen)
- TUN-Stack: [heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) (MIT)
