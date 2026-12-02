# -*- coding: utf-8 -*-
"""Cumiland Site-Sweep per ADB: Site oeffnen -> Videos? -> Thumbs? -> Video-Resolve."""
import subprocess, re, time, json, sys
import xml.etree.ElementTree as ET

ADB = ["adb", "-s", "192.168.8.120:5555"]
PKG = "com.cumiland"

def sh(*args, timeout=30):
    for attempt in range(2):
        try:
            return subprocess.run(ADB + list(args), capture_output=True, text=True,
                                  timeout=timeout, encoding="utf-8", errors="replace").stdout
        except subprocess.TimeoutExpired:
            if attempt == 1: return ""
            time.sleep(2)

def tap(x, y):
    sh("shell", "input", "tap", str(int(x)), str(int(y)))

def dump():
    sh("shell", "rm", "-f", "/sdcard/ui.xml")
    sh("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    out = sh("shell", "cat", "/sdcard/ui.xml")
    if "<hierarchy" not in out:
        return None
    try:
        return ET.fromstring(out)
    except Exception:
        return None

def bounds(n):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    if not m: return None
    l, t, r, b = map(int, m.groups())
    return l, t, r, b

def center(n):
    b = bounds(n)
    return ((b[0]+b[2])//2, (b[1]+b[3])//2) if b else None

def all_nodes(root):
    return list(root.iter("node"))

def find_edittext(root):
    for n in all_nodes(root):
        if "EditText" in n.get("class", ""):
            return n
    return None

def node_text(n):
    return (n.get("text") or n.get("content-desc") or "").strip()

def find_site_item(root, title):
    """Erstes Element, dessen Text dem Site-Titel entspricht (ohne EditText)."""
    tl = title.lower()
    cands = [n for n in all_nodes(root)
             if "EditText" not in n.get("class", "")
             and (n.get("text") or "").strip()]
    for n in cands:
        if node_text(n).lower() == tl:
            return n
    for n in cands:
        if tl in node_text(n).lower():
            return n
    return None

def status_texts(root):
    """TextViews im oberen Bereich = Statuszeile."""
    out = []
    for n in all_nodes(root):
        if "TextView" in n.get("class", ""):
            t = node_text(n)
            b = bounds(n)
            if t and b and b[1] < 500:
                out.append(t)
    return out[:6]

def first_video_tile(root):
    for n in all_nodes(root):
        if (n.get("content-desc") or "").startswith("VIDEO:"):
            return n
    return None

def top_activity():
    """Alle fokussierten Fenster (dumpsys kann mehrere mCurrentFocus-Zeilen liefern)."""
    out = sh("shell", "dumpsys", "window")
    ms = re.findall(r"m(?:Current|Focused)Focus=Window\{[^ ]+ u0 ([\w.]+/[\w.$]+)\}", out)
    ms += re.findall(r"mFocusedApp=ActivityRecord\{[^ ]+ u0 ([\w.]+/[\w.$]+)", out)
    return " | ".join(dict.fromkeys(ms)) if ms else "?"

def wait_focus(substr, timeout=12):
    """Wartet bis die App im Vordergrund ist."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        if substr in top_activity():
            return True
        time.sleep(1)
    return False

def logcat():
    return sh("logcat", "-d", "-s", "Cumiland", timeout=20)

def run_site(site_id, title):
    res = {"id": site_id, "title": title, "stage": "start", "notes": []}
    sh("shell", "am", "force-stop", PKG)
    sh("shell", "am", "force-stop", "org.videolan.vlc")
    sh("shell", "am", "start", "-n", f"{PKG}/.MainActivity")
    if not wait_focus("com.cumiland"):
        res["stage"] = "app-not-foreground"; return res
    # EditText kann einen Moment dauern (Fenster-Fokus raced mit stale windows)
    et = None
    for _ in range(6):
        time.sleep(1.0)
        root = dump()
        et = find_edittext(root) if root is not None else None
        if et is not None: break
    if et is None:
        res["stage"] = "main-no-edittext"; return res
    # Tippen + verifizieren (input text ist flaky - evtl. mehrmals)
    # query = Titel ohne Klammern (ids wie awm-* matchen url/title nicht);
    # Sonderzeichen wie ' kann input text nicht -> site_id als Fallback
    query_plain = re.sub(r"\s*\([^)]*\)", "", title).strip()
    queries = [query_plain]
    if query_plain != site_id: queries.append(site_id)
    typed = False
    root = None
    for qp in queries:
        query = qp.replace(" ", "%s")
        for _ in range(3):
            c = center(et); tap(*c); time.sleep(0.6)
            sh("shell", "input", "text", query)
            time.sleep(1.0)
            root = dump()
            et2 = find_edittext(root) if root is not None else None
            if et2 is not None and node_text(et2).lower() == qp.lower():
                typed = True; break
            for _ in range(30):
                sh("shell", "input", "keyevent", "KEYCODE_DEL")
        if typed: break
    if not typed:
        res["stage"] = "type-failed"
        res["notes"] = status_texts(root) if root is not None else []
        return res
    time.sleep(0.8)
    root = dump()
    item = find_site_item(root, title) if root is not None else None
    if item is None:  # Retry: Dump kann veraltet/leer sein
        time.sleep(1.5)
        root = dump()
        item = find_site_item(root, title) if root is not None else None
    if item is None:
        # evtl. Titel abweichend - erstes Element unter dem EditText
        res["stage"] = "site-not-found"
        res["notes"] = status_texts(root) if root is not None else []
        if root is not None:
            import xml.etree.ElementTree as _ET
            _ET.ElementTree(root).write(f"fail_{site_id}.xml", encoding="utf-8")
            res["notes"].append("dump->fail_" + site_id + ".xml")
        return res
    c = center(item); tap(*c)
    # warte auf SiteActivity-Fokus, dann auf Inhalt
    if not wait_focus("SiteActivity", timeout=8):
        res["stage"] = "site-activity-missing"
        res["activity"] = top_activity()
        return res
    deadline = time.time() + 10
    root = None
    while time.time() < deadline:
        time.sleep(2.5)
        root = dump()
        if root is None: continue
        sts = status_texts(root)
        joined = " | ".join(sts)
        if any(k in joined for k in ("Videos", "Kategorien", "keine", "Fehler", "fehler", "blockiert", "403", "Video")):
            break
    res["stage"] = "loaded"
    res["notes"] = status_texts(root) if root is not None else []
    lg = logcat()
    res["thumb_fail"] = lg.count("thumb fail") + lg.count("thumb leer")
    tile = first_video_tile(root) if root is not None else None
    if tile is None:
        # Evtl. Kategorien-Modus: "Videos"-Button tippen
        vids_btn = None
        for n in all_nodes(root):
            if node_text(n).strip().upper() == "VIDEOS" and bounds(n):
                vids_btn = n; break
        if vids_btn is not None:
            tap(*center(vids_btn))
            deadline = time.time() + 9
            while time.time() < deadline:
                time.sleep(3)
                root = dump()
                if root is None: continue
                tile = first_video_tile(root)
                if tile is not None: break
    if tile is None:
        res["stage"] = "no-videos"
        res["notes"] += status_texts(root) if root is not None else []
        return res
    res["videos"] = ">0"
    # Video antippen
    sh("logcat", "-c")
    c = center(tile); tap(*c)
    # warte auf Stream-Resolve (max 20s), chooser-Dialog beruecksichtigen
    stream_found = False
    deadline = time.time() + 12
    while time.time() < deadline and not stream_found:
        time.sleep(3)
        lg = logcat()
        if "player stream=" in lg:
            stream_found = True; break
        #Chooser-Dialog? -> erste Streaming-Option waehlen
        root = dump()
        if root is not None:
            dlg_items = [n for n in all_nodes(root)
                         if node_text(n).strip().upper().startswith(("MP4", "HLS", "PLAYER"))
                         and bounds(n)]
            if dlg_items:
                tap(*center(dlg_items[0]))
                time.sleep(4)
                lg = logcat()
                stream_found = "player stream=" in lg
    res["activity"] = top_activity()
    lg = logcat()
    m = re.search(r"player stream=(\S+)", lg)
    res["stream"] = "resolved" if m else "-"
    if m: res["stream_url"] = m.group(1)[:90]
    for pat in ("Videoquelle", "quell", "Stream", "Fallback", "WebView", "error", "Error"):
        for line in lg.splitlines():
            if pat in line and "thumb" not in line:
                res["notes"].append(line.strip()[:110]); break
    return res

def main():
    sites = json.load(open(sys.argv[1] if len(sys.argv) > 1 else "sweep_sites.json", encoding="utf-8"))
    results = []
    try:
        results = json.load(open("sweep_results.json", encoding="utf-8"))
    except Exception:
        pass
    TOOLING_FAIL = {"exception", "type-failed", "app-not-foreground",
                   "main-no-edittext", "site-activity-missing"}
    done = {r["id"] for r in results if r.get("stage") not in TOOLING_FAIL}
    sites = [s for s in sites if (s["id"] if isinstance(s, dict) else s) not in done]
    print(f"noch {len(sites)} Sites ({len(done)} erledigt)", flush=True)
    for s in sites:
        sid, title = (s["id"], s["title"]) if isinstance(s, dict) else (s, s)
        print(f"=== {sid} ({title}) ===", flush=True)
        try:
            r = run_site(sid, title)
        except Exception as e:
            r = {"id": sid, "title": title, "stage": "exception", "notes": [str(e)[:120]]}
        print(json.dumps(r, ensure_ascii=False), flush=True)
        results.append(r)
        json.dump(results, open("sweep_results.json", "w", encoding="utf-8"),
                  ensure_ascii=False, indent=1)
        sh("shell", "am", "force-stop", PKG)
        time.sleep(1)
    print("FERTIG")

if __name__ == "__main__":
    main()
