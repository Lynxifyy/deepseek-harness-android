package ai.deepseek.dsh.android;

import android.content.Context;
import android.content.res.Configuration;

/**
 * Applies the stored color scheme to an activity's configuration before its views are created.
 * The WebView inherits the same {@code uiMode}, so the client's {@code prefers-color-scheme}
 * follows the app's theme choice as well.
 */
final class ThemeSupport {

    private ThemeSupport() {}

    /**
     * Wraps an activity base context with the stored light or dark override.
     *
     * @param base the activity's base context
     * @return a context whose configuration carries the chosen color scheme
     */
    static Context wrap(Context base) {
        String theme = ServerStore.theme(base);
        if (ServerStore.THEME_SYSTEM.equals(theme)) return base;
        Configuration configuration = new Configuration(base.getResources().getConfiguration());
        int mask = Configuration.UI_MODE_NIGHT_MASK;
        int value = ServerStore.THEME_DARK.equals(theme)
                ? Configuration.UI_MODE_NIGHT_YES
                : Configuration.UI_MODE_NIGHT_NO;
        configuration.uiMode = (configuration.uiMode & ~mask) | value;
        return base.createConfigurationContext(configuration);
    }
}
