package com.github.nikipo.ussoi.network;

import androidx.annotation.NonNull;

import com.github.nikipo.ussoi.logging.AppLog;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Looks for a newer app release. Server releases share the repository and are skipped. */
public final class VersionChecker {

    private static final String RELEASES = "https://api.github.com/repos/nikipoatgit/USSOI-CAM/releases?per_page=30";
    /** One for all checks: each new one loads the certificates again and keeps threads for a while. */
    private static final OkHttpClient CLIENT = new OkHttpClient();
    private static final Pattern VERSION = Pattern.compile("v?\\.?(\\d+)\\.(\\d+)(?:\\.(\\d+))?");

    private VersionChecker() {
    }

    /** Calls {@code onNewer} on a background thread, only if there is a newer release. */
    public static void check(String current, Consumer<String> onNewer) {
        CLIENT.newCall(new Request.Builder().url(RELEASES).build()).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                AppLog.i("update", "Version check failed: " + NetworkErrors.describe(e));
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (!r.isSuccessful()) {
                        AppLog.i("update", "Version check failed: HTTP " + r.code());
                        return;
                    }
                    String newer = newest(current, publishedTags(new JSONArray(r.body().string())));
                    if (newer != null) onNewer.accept(newer);
                } catch (JSONException e) {
                    AppLog.w("update", "Version check failed: unexpected answer");
                }
            }
        });
    }

    private static List<String> publishedTags(JSONArray releases) throws JSONException {
        List<String> tags = new ArrayList<>();
        for (int i = 0; i < releases.length(); i++) {
            JSONObject release = releases.getJSONObject(i);
            if (!release.optBoolean("prerelease")) tags.add(release.getString("tag_name"));
        }
        return tags;
    }

    /** The highest app version above {@code current}, or null. */
    static String newest(String current, List<String> tags) {
        int[] best = parse(current);
        String newest = null;
        for (String tag : tags) {
            int[] version = tag.startsWith("server-") ? null : parse(tag);
            if (version != null && (best == null || compare(version, best) > 0)) {
                best = version;
                newest = version[0] + "." + version[1] + "." + version[2];
            }
        }
        return newest;
    }

    private static int[] parse(String text) {
        Matcher m = VERSION.matcher(text.trim());
        if (!m.matches()) return null;
        try {
            return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                    m.group(3) == null ? 0 : Integer.parseInt(m.group(3))};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int compare(int[] a, int[] b) {
        for (int i = 0; i < 3; i++) if (a[i] != b[i]) return Integer.compare(a[i], b[i]);
        return 0;
    }
}
