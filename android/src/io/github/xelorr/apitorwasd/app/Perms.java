// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

/** Разрешения Android: все нужные — одним запросом при первом запуске. */
final class Perms {
    private Perms() {}

    static String[] needed() {
        List<String> p = new ArrayList<String>();
        if (Build.VERSION.SDK_INT >= 31) {
            p.add(Manifest.permission.BLUETOOTH_SCAN);
            p.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else if (Build.VERSION.SDK_INT >= 23) {
            p.add(Manifest.permission.ACCESS_FINE_LOCATION);   // поиск BLE на Android 6–11
        }
        return p.toArray(new String[0]);
    }

    static boolean granted(Context c, String perm) {
        return Build.VERSION.SDK_INT < 23 || c.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean bluetoothGranted(Context c) {
        for (String p : needed()) if (!granted(c, p)) return false;
        return true;
    }

    static String[] missing(Context c) {
        List<String> out = new ArrayList<String>();
        for (String p : needed()) if (!granted(c, p)) out.add(p);
        return out.toArray(new String[0]);
    }

    static void request(Activity a, int code) {
        String[] m = missing(a);
        if (m.length > 0 && Build.VERSION.SDK_INT >= 23) a.requestPermissions(m, code);
    }

    /** Геолокация включена (Android 6–11 без неё не ищет BLE). */
    static boolean locationOn(Context c) {
        if (Build.VERSION.SDK_INT < 23) return true;
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) return true;
        if (Build.VERSION.SDK_INT >= 28) return lm.isLocationEnabled();
        try {
            return lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        } catch (RuntimeException e) {
            return true;
        }
    }
}
