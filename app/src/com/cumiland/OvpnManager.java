package com.cumiland;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;

import java.util.ArrayList;
import java.util.List;

import de.blinkt.openvpn.api.APIVpnProfile;
import de.blinkt.openvpn.api.IOpenVPNAPIService;
import de.blinkt.openvpn.api.IOpenVPNStatusCallback;

/**
 * Client fuer die Remote-API von "OpenVPN for Android"
 * (de.blinkt.openvpn, Official/ICS-Variante). Erlaubt Cumiland,
 * OVPN-Profile zu starten/stoppen - dasselbe Interface das der
 * offizielle remoteExample-Client benutzt.
 *
 * Voraussetzung: OpenVPN for Android installiert + in dessen
 * Einstellungen "Externe App-Steuerung" erlaubt (prepare()-Intent).
 */
public class OvpnManager {

    public static final String PKG = "de.blinkt.openvpn";

    public interface Listener {
        void onState(String state, String message);
        void onProfiles(List<APIVpnProfile> profiles);
        void onError(String msg);
    }

    private final Activity activity;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private IOpenVPNAPIService service;
    private boolean bound;
    private boolean permitted;      // prepare() lieferte keinen Intent mehr
    private String lastState = "UNKNOWN";
    private String lastMessage = "";
    private final List<APIVpnProfile> profiles = new ArrayList<>();

    private final IOpenVPNStatusCallback cb = new IOpenVPNStatusCallback.Stub() {
        @Override public void newStatus(String uuid, String state, String message, String level) {
            lastState = state;
            lastMessage = message == null ? "" : message;
            ui.post(() -> listener.onState(state, message));
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            service = IOpenVPNAPIService.Stub.asInterface(binder);
            ui.post(() -> {
                // Zuerst API-Berechtigung pruefen - sonst wirft der
                // Service SecurityException("Unauthorized OpenVPN API Caller")
                try {
                    Intent i = service.prepare(activity.getPackageName());
                    android.util.Log.i("Cumiland", "ovpn prepare -> " + (i == null ? "null(permitted)" : i.toString()));
                    permitted = (i == null);
                    if (!permitted) {
                        showApiPermissionDialog(i);
                    } else {
                        try { service.registerStatusCallback(cb); } catch (Exception ignored) {}
                        loadProfiles();
                    }
                } catch (Exception e) {
                    android.util.Log.w("Cumiland", "ovpn prepare failed", e);
                    listener.onError("OpenVPN-API: " + e.getMessage());
                }
            });
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            service = null;
        }
    };

    public OvpnManager(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
    }

    public boolean isInstalled() {
        try {
            activity.getPackageManager().getPackageInfo(PKG, 0);
            return true;
        } catch (Exception e) { return false; }
    }

    public boolean isBound() { return bound && service != null; }
    public boolean isPermitted() { return permitted; }
    public String getState() { return lastState; }
    public String getMessage() { return lastMessage; }
    public List<APIVpnProfile> getProfiles() { return profiles; }
    public boolean isConnected() {
        return "CONNECTED".equals(lastState) || "AUTH".equals(lastState)
                || "CONNECTING".equals(lastState) || "WAIT".equals(lastState)
                || "RECONNECTING".equals(lastState);
    }

    /** Service binden (idempotent). */
    public void bind() {
        if (bound) return;
        Intent i = new Intent(IOpenVPNAPIService.class.getName());
        i.setPackage(PKG);
        try {
            bound = activity.bindService(i, conn, Context.BIND_AUTO_CREATE);
        } catch (Exception e) {
            listener.onError("OpenVPN-App nicht erreichbar: " + e.getMessage());
        }
    }

    public void unbind() {
        if (!bound) return;
        try {
            if (service != null) service.unregisterStatusCallback(cb);
        } catch (RemoteException ignored) {}
        try { activity.unbindService(conn); } catch (Exception ignored) {}
        bound = false;
        service = null;
    }

    /** Nach Berechtigungs-Dialog erneut profiles laden.
     *  Wird bei jedem onResume aufgerufen; laedt nur beim
     *  Uebergang nicht-erlaubt -> erlaubt (sonst Popup-Flut). */
    public void onPermissionResult() {
        if (service == null) return;
        try {
            Intent i = service.prepare(activity.getPackageName());
            boolean nowPermitted = (i == null);
            if (nowPermitted && !permitted) {
                permitted = true;
                try { service.registerStatusCallback(cb); } catch (Exception ignored) {}
                loadProfiles();
            } else {
                permitted = nowPermitted;
            }
        } catch (Exception e) {
            listener.onError("OpenVPN-API: " + e.getMessage());
        }
    }

    /** Erklaer-Dialog vor dem OpenVPN-Bestaetigungsdialog:
     *  was passiert, dann wird die OpenVPN-App-Seite geoeffnet. */
    private void showApiPermissionDialog(Intent confirmIntent) {
        new android.app.AlertDialog.Builder(activity)
                .setTitle("OpenVPN-Steuerung erlauben")
                .setMessage("Damit Cumiland OpenVPN-Profile starten und trennen kann, "
                        + "muss die OpenVPN-App dies einmalig freigeben.\n\n"
                        + "Gleich oeffnet sich die OpenVPN-App mit einem Bestaetigungsdialog "
                        + "- bitte dort mit OK bestaetigen.")
                .setPositiveButton("Weiter", (d, w) -> {
                    try { activity.startActivity(confirmIntent); }
                    catch (Exception e) { listener.onError("OpenVPN-Freigabe fehlgeschlagen: " + e.getMessage()); }
                })
                .setNegativeButton("Spaeter", null)
                .show();
    }

    /** Intent fuer die Android-VPN-Freigabe (VpnService.prepare),
     *  null wenn OpenVPN die Berechtigung schon hat. */
    public Intent vpnPermissionIntent() {
        if (service == null) return null;
        try { return service.prepareVPNService(); }
        catch (Exception e) { return null; }
    }

    private void loadProfiles() {
        try {
            profiles.clear();
            profiles.addAll(service.getProfiles());
            listener.onProfiles(new ArrayList<>(profiles));
        } catch (Exception e) {
            listener.onError("Profile laden fehlgeschlagen: " + e.getMessage());
        }
    }

    public void refreshProfiles() { if (service != null) loadProfiles(); }

    public void startProfile(String uuid) {
        if (service == null) { listener.onError("nicht verbunden"); return; }
        try { service.startProfile(uuid); }
        catch (Exception e) { listener.onError("startProfile: " + e.getMessage()); }
    }

    public void startConfig(String name, String config) {
        if (service == null) { listener.onError("nicht verbunden"); return; }
        new Thread(() -> {
            try {
                APIVpnProfile p = service.addNewVPNProfile(name, false, config);
                service.startProfile(p.mUUID);
            } catch (Exception e) {
                ui.post(() -> listener.onError("startConfig: " + e.getMessage()));
            }
        }, "ovpn-start").start();
    }

    public void disconnect() {
        if (service == null) return;
        try { service.disconnect(); } catch (Exception ignored) {}
    }

    /** .ovpn-Dateiinhalt als String (für startConfig). */
    public static String readFile(java.io.File f) throws java.io.IOException {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toString("UTF-8");
    }
}
