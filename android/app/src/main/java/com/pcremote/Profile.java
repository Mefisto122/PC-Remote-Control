package com.pcremote;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A saved computer profile. Stored in SharedPreferences as a JSON array. */
public class Profile {
    public String id = "";
    public String name = "";
    public String url = "";
    public String fingerprint = "";
    public String deviceId = "";
    public String deviceToken = "";
    public String mac = "";
    public String relayHost = "";
    public int relayPort = 9443;
    public String relayRoom = "";
    public String relaySecret = "";

    public boolean hasRelay() {
        return relayHost != null && !relayHost.isEmpty() && relayRoom != null && !relayRoom.isEmpty()
                && relaySecret != null && !relaySecret.isEmpty();
    }

    public String relayCode() {
        return hasRelay() ? "PCR1|" + relayHost + "|" + relayPort + "|" + relayRoom + "|" + relaySecret : "";
    }

    /** Parses "PCR1|host|port|room|secret". Returns false when the code is invalid. */
    public boolean setRelayCode(String code) {
        String value = code == null ? "" : code.trim();
        if (value.isEmpty()) { relayHost = ""; relayRoom = ""; relaySecret = ""; return true; }
        String[] parts = value.split("\\|");
        if (parts.length != 5 || !parts[0].equalsIgnoreCase("PCR1")) return false;
        try {
            int port = Integer.parseInt(parts[2]);
            if (port <= 0 || port > 65535) return false;
            if (parts[1].isEmpty() || parts[3].isEmpty() || parts[4].isEmpty()) return false;
            relayHost = parts[1];
            relayPort = port;
            relayRoom = parts[3];
            relaySecret = parts[4];
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("url", url);
            o.put("fingerprint", fingerprint);
            o.put("deviceId", deviceId);
            o.put("deviceToken", deviceToken);
            o.put("mac", mac);
            o.put("relayHost", relayHost);
            o.put("relayPort", relayPort);
            o.put("relayRoom", relayRoom);
            o.put("relaySecret", relaySecret);
        } catch (Exception ignored) { }
        return o;
    }

    public static Profile fromJson(JSONObject o) {
        Profile p = new Profile();
        p.id = o.optString("id", "");
        p.name = o.optString("name", "");
        p.url = o.optString("url", "");
        p.fingerprint = o.optString("fingerprint", "");
        p.deviceId = o.optString("deviceId", "");
        p.deviceToken = o.optString("deviceToken", "");
        p.mac = o.optString("mac", "");
        p.relayHost = o.optString("relayHost", "");
        p.relayPort = o.optInt("relayPort", 9443);
        p.relayRoom = o.optString("relayRoom", "");
        p.relaySecret = o.optString("relaySecret", "");
        return p;
    }

    public static String newId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("pc_remote", Context.MODE_PRIVATE);
    }

    public static List<Profile> loadAll(Context c) {
        List<Profile> list = new ArrayList<>();
        try {
            String raw = prefs(c).getString("profiles", "[]");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) list.add(fromJson(arr.getJSONObject(i)));
        } catch (Exception ignored) { }
        return list;
    }

    public static void saveAll(Context c, List<Profile> list) {
        JSONArray arr = new JSONArray();
        for (Profile p : list) arr.put(p.toJson());
        prefs(c).edit().putString("profiles", arr.toString()).apply();
    }

    public static String activeId(Context c) {
        return prefs(c).getString("active_id", "");
    }

    public static void setActiveId(Context c, String id) {
        prefs(c).edit().putString("active_id", id).apply();
    }
}
