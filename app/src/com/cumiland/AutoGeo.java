package com.cumiland;

import android.content.Context;

import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

import de.blinkt.openvpn.api.APIVpnProfile;

/**
 * Auto-Modus: bei Geo-Block (HTTP 403/451, Cloudflare, Access-Denied)
 * automatisch Proxy rotieren oder ein passendes OVPN-Profil starten.
 *
 * Modi (SharedPreferences "cumiland"):
 *   auto_mode    = "off" | "proxy" | "vpn"
 *   auto_country = "any" | "us" | "de" | "nl" | "gb" | "fr"
 *
 * „Test ob brauchbar":
 *  - Proxy: nur aus der bereits getesteten Proxy-Liste, plus echter
 *    Seiten-Retry als Funktionsnachweis.
 *  - VPN: nach CONNECTED wird die Exit-IP über ip-api.com geprüft -
 *    weicht das Land vom Wunsch ab, wird das naechste Profil versucht.
 */
public class AutoGeo {

    public static final String MODE_OFF = "off";
    public static final String MODE_PROXY = "proxy";
    public static final String MODE_VPN = "vpn";
    public static final String MODE_OPAL = "opal";

    private static final String K_MODE = "auto_mode";
    private static final String K_COUNTRY = "auto_country";

    private static final String[] COUNTRY_KEYS = {"any", "us", "de", "nl", "gb", "fr"};
    private static final String[] COUNTRY_LABELS = {
            "auto (beliebiges Land)", "USA", "Deutschland", "Niederlande",
            "United Kingdom", "Frankreich"
    };

    public static String[] countryKeys() { return COUNTRY_KEYS.clone(); }
    public static String[] countryLabels() { return COUNTRY_LABELS.clone(); }

    private static android.content.SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("cumiland", Context.MODE_PRIVATE);
    }

    public static String getMode(Context c) {
        // Standard: Auto-Proxy - reagiert nur auf block-artige Fehler,
        // Nutzer kann in den Einstellungen auf VPN oder aus stellen.
        return sp(c).getString(K_MODE, MODE_PROXY);
    }

    public static void setMode(Context c, String mode) {
        sp(c).edit().putString(K_MODE, mode).apply();
    }

    public static String getCountry(Context c) {
        String cc = sp(c).getString(K_COUNTRY, "any");
        return cc == null || cc.isEmpty() ? "any" : cc;
    }

    public static void setCountry(Context c, String cc) {
        sp(c).edit().putString(K_COUNTRY, cc).apply();
    }

    public static String modeLabel(String mode) {
        if (MODE_PROXY.equals(mode)) return "Proxy";
        if (MODE_VPN.equals(mode)) return "VPN";
        if (MODE_OPAL.equals(mode)) return "Opal";
        return "aus";
    }

    public static String countryLabel(String cc) {
        for (int i = 0; i < COUNTRY_KEYS.length; i++)
            if (COUNTRY_KEYS[i].equals(cc)) return COUNTRY_LABELS[i];
        return cc;
    }

    /** Sieht der Fehler nach Geo-Block/IP-Sperre aus? */
    public static boolean looksLikeBlock(String error) {
        if (error == null) return false;
        String e = error.toLowerCase();
        return e.contains("http 403") || e.contains("http 451")
                || e.contains("forbidden") || e.contains("access denied")
                || e.contains("blocked") || e.contains("captcha")
                || e.contains("cloudflare") || e.contains("attention required")
                || e.contains("http 429");
    }

    /** Profile, deren Name zum gewuenschten Land passt ("any" = alle). */
    public static List<APIVpnProfile> matchProfiles(List<APIVpnProfile> ps, String country) {
        List<APIVpnProfile> out = new ArrayList<>();
        if (ps == null) return out;
        String[] tokens = countryTokens(country);
        for (APIVpnProfile p : ps) {
            if (tokens.length == 0 || p == null || p.mName == null) {
                if (tokens.length == 0) out.add(p);
                continue;
            }
            String n = p.mName.toLowerCase();
            for (String t : tokens) if (n.contains(t)) { out.add(p); break; }
        }
        return out;
    }

    private static String[] countryTokens(String cc) {
        if (cc == null || "any".equals(cc)) return new String[0];
        switch (cc) {
            case "us": return new String[]{"usa", "united states", "u.s.", "us-", "_us", "us_", "-us ", " us "};
            case "de": return new String[]{"germany", "deutschland", "de-", "_de", "de_", "-de "};
            case "nl": return new String[]{"netherlands", "niederlande", "nl-", "_nl", "nl_", "-nl "};
            case "gb": return new String[]{"united kingdom", "britain", "england", "uk", "gb-", "_gb", "gb_"};
            case "fr": return new String[]{"france", "fr-", "_fr", "fr_", "-fr "};
            default: return new String[0];
        }
    }

    /**
     * Exit-Land der aktuellen Verbindung prüfen (ip-api.com, direkt -
     * geht nach OVPN-Connect automatisch durch den Tunnel).
     * Liefert ISO-Code ("US","DE",...) oder null bei Fehler.
     */
    public static String checkExitCountry() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(
                    "http://ip-api.com/json/?fields=countryCode").openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestProperty("User-Agent", "Cumiland/1.0");
            int code = c.getResponseCode();
            if (code != 200) return null;
            InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            JSONObject j = new JSONObject(bos.toString("UTF-8"));
            String cc = j.optString("countryCode", "");
            return cc.length() == 2 ? cc.toUpperCase() : null;
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
