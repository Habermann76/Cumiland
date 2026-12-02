# -*- coding: utf-8 -*-
"""Sweep-Ergebnisse klassifizieren -> app/assets/site-status.json + Bericht."""
import json, re, sys
from collections import Counter, defaultdict

RES = "sweep_results.json"
SITES = "app/assets/sites.json"
OUT = "app/assets/site-status.json"

def classify(x):
    notes = " ".join(x.get("notes", [])).lower()
    stage = x.get("stage", "")
    if re.search(r"http 40[13]|http 451|\b403\b|\b451\b|forbidden|captcha|cloudflare|access denied|attention required", notes):
        return "geo"
    if "login" in notes or "anmelden" in notes or "password" in notes or "mitglieder" in notes:
        return "login"
    if stage == "loaded":
        return "ok"
    if "0 videos" in notes:
        return "empty"
    if ("keine eintraege" in notes or "leere" in notes or "resolve host" in notes
            or "nicht unterstuetzt" in notes or "404" in notes):
        return "broken"
    return None  # unbekannt/wird nicht gemerkt

def main():
    results = json.load(open(RES, encoding="utf-8"))
    status = {}
    cats = defaultdict(list)
    for x in results:
        st = classify(x)
        if st:
            status[x["id"]] = st
            cats[st].append(x["id"])
    # sites.json-Titel fuer Bericht
    titles = {s["id"]: s["title"] for s in json.load(open(SITES, encoding="utf-8"))}
    json.dump(status, open(OUT, "w", encoding="utf-8"), indent=0, sort_keys=True)

    print(f"=== SITE-STATUS ({len(status)} von {len(results)} Messungen) ===")
    for st in ("ok", "geo", "login", "broken", "empty"):
        ids = cats.get(st, [])
        print(f"\n[{st.upper()}] {len(ids)}")
        for i in ids:
            print(f"  {titles.get(i, i)}")
    # Playback-Statistik
    streams = [x for x in results if x.get("stream") == "resolved"]
    web = [x for x in results if "WebActivity" in x.get("activity", "")]
    print(f"\n=== PLAYBACK ({len(results)} Sites mit Video-Test) ===")
    print(f"direkter Stream: {len(streams)} | WebView-Fallback: {len(web)}")
    for x in streams:
        print(f"  OK {titles.get(x['id'], x['id'])}: {(x.get('stream_url') or '')[:80]}")
    # Thumbnail-Fehler
    tf = [(x['id'], x.get('thumb_fail', 0)) for x in results if x.get('thumb_fail')]
    if tf:
        print("\n=== THUMB-FAILS ===")
        for i, n in tf: print(f"  {titles.get(i, i)}: {n}")

if __name__ == "__main__":
    main()
