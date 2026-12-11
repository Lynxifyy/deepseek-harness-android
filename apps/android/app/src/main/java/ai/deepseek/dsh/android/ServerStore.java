package ai.deepseek.dsh.android;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Remembers the last Host this device connected to and a short list of recent Hosts. */
public final class ServerStore {

    private static final String PREFS_NAME = "dsh.hosts";
    private static final String KEY_CURRENT = "current";
    private static final String KEY_RECENT = "recent";
    private static final String KEY_LOCAL = "local";
    private static final String KEY_THEME = "theme";
    private static final int RECENT_LIMIT = 6;

    /** Theme values understood by {@link #theme(Context)} and the WebView's color scheme. */
    public static final String THEME_SYSTEM = "system";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";

    private ServerStore() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /**
     * Returns the Host address used most recently.
     *
     * @param context application context
     * @return the stored URL, or {@code null} when this device has not connected yet
     */
    public static String currentHost(Context context) {
        return prefs(context).getString(KEY_CURRENT, null);
    }

    /**
     * Stores the current Host and moves it to the front of the recent list.
     *
     * @param context application context
     * @param url canonical Host URL produced by {@link ServerUrls#normalize(String)}
     */
    public static void remember(Context context, String url) {
        SharedPreferences prefs = prefs(context);
        List<String> recent = recent(context);
        recent.remove(url);
        recent.add(0, url);
        while (recent.size() > RECENT_LIMIT) recent.remove(recent.size() - 1);
        prefs.edit().putString(KEY_CURRENT, url).putString(KEY_RECENT, encode(recent)).apply();
    }

    /**
     * Removes one Host from the recent list. The current Host is kept: clearing it would leave the
     * app without a start address after the next launch.
     *
     * @param context application context
     * @param url Host URL to forget
     */
    public static void forget(Context context, String url) {
        List<String> recent = recent(context);
        if (!recent.remove(url)) return;
        prefs(context).edit().putString(KEY_RECENT, encode(recent)).apply();
    }

    /**
     * Returns the recent Hosts, most recent first.
     *
     * @param context application context
     * @return a fresh, modifiable list; empty when nothing has been stored
     */
    public static List<String> recent(Context context) {
        String stored = prefs(context).getString(KEY_RECENT, null);
        if (stored == null) return new ArrayList<>();
        try {
            JSONArray array = new JSONArray(stored);
            List<String> urls = new ArrayList<>(array.length());
            for (int i = 0; i < array.length(); i++) {
                String url = array.optString(i, null);
                if (url != null && !url.isEmpty()) urls.add(url);
            }
            return urls;
        } catch (JSONException malformed) {
            return new ArrayList<>();
        }
    }

    /**
     * Whether the next launch should run the Host on this device instead of connecting to one.
     * A device that has never stored a Host runs locally, which needs no computer.
     *
     * @param context application context
     * @return {@code true} when the bundled Host should start
     */
    public static boolean prefersLocalHost(Context context) {
        SharedPreferences prefs = prefs(context);
        return prefs.getBoolean(KEY_LOCAL, prefs.getString(KEY_CURRENT, null) == null);
    }

    /**
     * Records whether the next launch runs the Host on this device.
     *
     * @param context application context
     * @param prefer {@code true} to run the bundled Host
     */
    public static void prefersLocalHost(Context context, boolean prefer) {
        prefs(context).edit().putBoolean(KEY_LOCAL, prefer).apply();
    }

    /**
     * Returns the app's color scheme preference.
     *
     * @param context application context
     * @return {@link #THEME_LIGHT}, {@link #THEME_DARK}, or {@link #THEME_SYSTEM}
     */
    public static String theme(Context context) {
        return prefs(context).getString(KEY_THEME, THEME_SYSTEM);
    }

    /**
     * Records the app's color scheme preference.
     *
     * @param context application context
     * @param theme {@link #THEME_LIGHT}, {@link #THEME_DARK}, or {@link #THEME_SYSTEM}
     */
    public static void theme(Context context, String theme) {
        prefs(context).edit().putString(KEY_THEME, theme).apply();
    }

    private static String encode(List<String> urls) {
        JSONArray array = new JSONArray();
        for (String url : Collections.unmodifiableList(urls)) array.put(url);
        return array.toString();
    }
}
