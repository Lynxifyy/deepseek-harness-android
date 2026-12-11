package ai.deepseek.dsh.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

/**
 * Native settings for the DSH shell: color scheme, first-launch behavior, storage cleanup, and
 * version information. Every action is local to this device and requires no Host connection.
 */
public final class SettingsActivity extends Activity {

    private static final String SOURCE_URL = "https://github.com/Lynxifyy/deepseek-harness-android";
    private static final String RELEASES_URL = SOURCE_URL + "/releases/latest";
    private static final String DOCS_URL = SOURCE_URL + "/blob/master/apps/android/README.md";

    private LinearLayout list;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(ThemeSupport.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.settings_title);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(getColor(R.color.dsh_surface));
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(8), 0, dp(24));
        scroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        section(R.string.settings_section_general);
        toggleRow(R.string.settings_run_on_device, R.string.settings_run_on_device_summary,
                ServerStore.prefersLocalHost(this), ServerStore::prefersLocalHost);

        section(R.string.settings_section_appearance);
        row(R.string.settings_theme_title, themeSummary(), view -> chooseTheme());

        section(R.string.settings_section_storage);
        row(R.string.settings_clear_cache, R.string.settings_clear_cache_summary, view -> clearCache());
        row(R.string.settings_clear_cookies, R.string.settings_clear_cookies_summary, view -> clearCookies());
        row(R.string.settings_clear_runtime, R.string.settings_clear_runtime_summary, view -> resetRuntime());
        row(R.string.settings_open_downloads, R.string.settings_open_downloads_summary, view -> openDownloads());

        section(R.string.settings_section_about);
        infoRow(getString(R.string.settings_about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
        row(R.string.settings_about_source, SOURCE_URL, view -> openUrl(SOURCE_URL));
        row(R.string.settings_about_releases, RELEASES_URL, view -> openUrl(RELEASES_URL));
        row(R.string.settings_about_docs, DOCS_URL, view -> openUrl(DOCS_URL));
    }

    private String themeSummary() {
        switch (ServerStore.theme(this)) {
            case ServerStore.THEME_LIGHT:
                return getString(R.string.settings_theme_light);
            case ServerStore.THEME_DARK:
                return getString(R.string.settings_theme_dark);
            default:
                return getString(R.string.settings_theme_system);
        }
    }

    private void chooseTheme() {
        String[] values = {
                ServerStore.THEME_SYSTEM, ServerStore.THEME_LIGHT, ServerStore.THEME_DARK,
        };
        String[] labels = {
                getString(R.string.settings_theme_system),
                getString(R.string.settings_theme_light),
                getString(R.string.settings_theme_dark),
        };
        int checked = 0;
        String current = ServerStore.theme(this);
        for (int index = 0; index < values.length; index++) {
            if (values[index].equals(current)) checked = index;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_theme_title)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    ServerStore.theme(this, values[which]);
                    dialog.dismiss();
                    recreate();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void clearCache() {
        deleteChildren(getCacheDir());
        deleteChildren(getCodeCacheDir());
        toast(R.string.settings_clear_done);
    }

    private void clearCookies() {
        CookieManager cookies = CookieManager.getInstance();
        cookies.removeAllCookies(null);
        cookies.flush();
        toast(R.string.settings_clear_done);
    }

    private void resetRuntime() {
        new AlertDialog.Builder(this)
                .setMessage(R.string.settings_clear_runtime_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    // Deleting the marker forces the next start to re-extract; the running Host keeps
                    // its open files until then, so sessions on disk are never touched.
                    File marker = new File(new File(getFilesDir(), "runtime"), LocalHost.VERSION_MARKER_NAME);
                    if (marker.isFile() && !marker.delete()) {
                        toast(R.string.download_failed);
                        return;
                    }
                    toast(R.string.settings_clear_done);
                })
                .show();
    }

    private void openDownloads() {
        try {
            startActivity(new Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS));
        } catch (ActivityNotFoundException unavailable) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_SETTINGS));
            } catch (ActivityNotFoundException missing) {
                toast(R.string.download_failed);
            }
        }
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException unavailable) {
            toast(R.string.file_chooser_unavailable);
        }
    }

    private void section(int title) {
        TextView header = new TextView(this);
        header.setText(title);
        header.setTextSize(13);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setTextColor(getColor(R.color.dsh_text_secondary));
        header.setPadding(dp(20), dp(20), dp(20), dp(6));
        list.addView(header);
    }

    private void row(int title, CharSequence summary, View.OnClickListener onClick) {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(20), dp(14), dp(20), dp(14));
        container.setBackgroundResource(selectableBackground());
        container.setOnClickListener(onClick);
        container.setFocusable(true);

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(16);
        titleView.setTextColor(getColor(R.color.dsh_text_primary));
        container.addView(titleView);

        if (summary != null && summary.length() > 0) {
            TextView summaryView = new TextView(this);
            summaryView.setText(summary);
            summaryView.setTextSize(13);
            summaryView.setTextColor(getColor(R.color.dsh_text_secondary));
            summaryView.setPadding(0, dp(3), 0, 0);
            container.addView(summaryView);
        }
        list.addView(container);
    }

    private void row(int title, int summary, View.OnClickListener onClick) {
        row(title, getString(summary), onClick);
    }

    private void toggleRow(int title, int summary, boolean checked,
            java.util.function.BiConsumer<Context, Boolean> apply) {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.HORIZONTAL);
        container.setPadding(dp(20), dp(14), dp(20), dp(14));
        container.setBackgroundResource(selectableBackground());
        container.setFocusable(true);
        container.setGravity(android.view.Gravity.CENTER_VERTICAL);

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(16);
        titleView.setTextColor(getColor(R.color.dsh_text_primary));
        text.addView(titleView);
        TextView summaryView = new TextView(this);
        summaryView.setText(summary);
        summaryView.setTextSize(13);
        summaryView.setTextColor(getColor(R.color.dsh_text_secondary));
        summaryView.setPadding(0, dp(3), 0, 0);
        text.addView(summaryView);
        container.addView(text);

        CheckBox check = new CheckBox(this);
        check.setChecked(checked);
        check.setClickable(false);
        container.addView(check);
        container.setOnClickListener(view -> {
            boolean next = !check.isChecked();
            check.setChecked(next);
            apply.accept(this, next);
        });
        list.addView(container);
    }

    private void infoRow(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(14);
        view.setTextColor(getColor(R.color.dsh_text_secondary));
        view.setPadding(dp(20), dp(14), dp(20), dp(14));
        list.addView(view);
    }

    private int selectableBackground() {
        android.util.TypedValue value = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true);
        return value.resourceId;
    }

    private static void deleteChildren(File directory) {
        File[] children = directory.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) deleteChildren(child);
            child.delete();
        }
    }

    private void toast(int message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
