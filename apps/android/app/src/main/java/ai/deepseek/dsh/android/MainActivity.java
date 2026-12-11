package ai.deepseek.dsh.android;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Hosts the DSH Web application in a WebView so the Android build renders the same client, icons,
 * menus, and features as the browser and desktop applications.
 *
 * <p>The activity also owns the native connect screen shown before a Host address exists and when
 * the user changes Hosts, and an unreachable-Host screen with retry.
 */
public final class MainActivity extends Activity {

    private static final String TAG = "DshAndroid";

    private static final String STATE_CURRENT_URL = "dsh.currentUrl";
    private static final String STATE_CONNECT_VISIBLE = "dsh.connectVisible";
    private static final String STATE_ERROR_VISIBLE = "dsh.errorVisible";
    private static final String STATE_ERROR_TEXT = "dsh.errorText";

    private static final int REQUEST_FILE_CHOOSER = 10;
    private static final int REQUEST_WEB_PERMISSIONS = 11;
    private static final int REQUEST_STORAGE_PERMISSION = 12;

    private static final String JS_BRIDGE_NAME = "DshAndroid";
    private static final int RENDERER_CRASH_LIMIT = 3;
    private static final long RENDERER_CRASH_WINDOW_MS = 30_000;

    private View root;
    private View appBar;
    private View backButton;
    private View refreshButton;
    private WebView webView;
    private ProgressBar pageProgress;
    private View popupLayer;
    private FrameLayout popupContainer;
    private TextView popupTitle;
    private WebView popupView;
    private View connectPanel;
    private View errorPanel;
    private View bootPanel;
    private TextView bootTitle;
    private TextView bootStatus;
    private ProgressBar bootProgress;
    private Button bootRetryButton;
    private Button bootConnectButton;
    private EditText urlInput;
    private LinearLayout recentList;
    private TextView recentHeader;
    private TextView errorMessage;

    private LocalHost localHost;
    private String currentUrl;
    private ValueCallback<Uri[]> pendingFileChooser;
    private PermissionRequest pendingWebPermission;
    private Runnable pendingStorageAction;
    private boolean downloadBridgeInstalled;
    private long lastBackPress;
    private String appliedTheme;
    private int rendererCrashes;
    private long lastRendererCrashAt;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(ThemeSupport.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        appliedTheme = ServerStore.theme(this);
        setContentView(R.layout.activity_main);
        bindViews();
        applySystemBars();
        applyWindowInsets();
        configureWebView();
        restoreOrConnect(savedInstanceState);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyDeepLink(intent);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        webView.saveState(outState);
        outState.putString(STATE_CURRENT_URL, currentUrl);
        outState.putBoolean(STATE_CONNECT_VISIBLE, connectPanel.getVisibility() == View.VISIBLE);
        outState.putBoolean(STATE_ERROR_VISIBLE, errorPanel.getVisibility() == View.VISIBLE);
        outState.putString(STATE_ERROR_TEXT, errorMessage.getText().toString());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!ServerStore.theme(this).equals(appliedTheme)) {
            recreate();
            return;
        }
        if (webView != null) webView.onResume();
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.onPause();
            CookieManager.getInstance().flush();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (localHost != null && !isChangingConfigurations()) localHost.stop();
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applySystemBars();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (popupLayer.getVisibility() == View.VISIBLE) {
            closePopup();
            return;
        }
        if (connectPanel.getVisibility() == View.VISIBLE) {
            if (currentUrl != null) {
                showWeb();
            } else {
                finish();
            }
            return;
        }
        if (bootPanel.getVisibility() == View.VISIBLE) {
            if (bootConnectButton.getVisibility() == View.VISIBLE) {
                ServerStore.prefersLocalHost(this, false);
                showConnectPanel(null);
            } else {
                toast(getString(R.string.local_host_starting));
            }
            return;
        }
        if (errorPanel.getVisibility() == View.VISIBLE) {
            showConnectPanel(currentUrl);
            return;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackPress < 2000) {
            super.onBackPressed();
        } else {
            lastBackPress = now;
            toast(getString(R.string.back_to_exit));
        }
    }

    private void bindViews() {
        root = findViewById(R.id.root);
        appBar = findViewById(R.id.app_bar);
        webView = findViewById(R.id.web_view);
        pageProgress = findViewById(R.id.page_progress);
        popupLayer = findViewById(R.id.popup_layer);
        popupContainer = findViewById(R.id.popup_container);
        popupTitle = findViewById(R.id.popup_title);
        connectPanel = findViewById(R.id.connect_panel);
        errorPanel = findViewById(R.id.error_panel);
        bootPanel = findViewById(R.id.boot_panel);
        bootTitle = findViewById(R.id.boot_title);
        bootStatus = findViewById(R.id.boot_status);
        bootProgress = findViewById(R.id.boot_progress);
        bootRetryButton = findViewById(R.id.boot_retry_button);
        bootConnectButton = findViewById(R.id.boot_connect_button);
        urlInput = findViewById(R.id.url_input);
        recentList = findViewById(R.id.recent_list);
        recentHeader = findViewById(R.id.recent_header);
        errorMessage = findViewById(R.id.error_message);

        Button connectButton = findViewById(R.id.connect_button);
        Button pasteButton = findViewById(R.id.paste_button);
        Button retryButton = findViewById(R.id.retry_button);
        Button changeHostButton = findViewById(R.id.change_host_button);
        Button runLocalButton = findViewById(R.id.run_local_button);

        backButton = findViewById(R.id.app_bar_back);
        refreshButton = findViewById(R.id.app_bar_refresh);
        ImageButton settings = findViewById(R.id.app_bar_settings);
        backButton.setOnClickListener(view -> navigateBack());
        refreshButton.setOnClickListener(view -> {
            if (webView != null) webView.reload();
        });
        settings.setOnClickListener(view ->
                startActivity(new Intent(this, SettingsActivity.class)));
        findViewById(R.id.popup_close).setOnClickListener(view -> closePopup());

        Button cloudButton = findViewById(R.id.cloud_button);
        cloudButton.setVisibility(CloudHost.isConfigured() ? View.VISIBLE : View.GONE);
        cloudButton.setOnClickListener(view -> connect(CloudHost.URL));

        connectButton.setOnClickListener(view -> connectFromInput());
        pasteButton.setOnClickListener(view -> pasteLoginLink());
        retryButton.setOnClickListener(view -> retryCurrentHost());
        changeHostButton.setOnClickListener(view -> showConnectPanel(currentUrl));
        runLocalButton.setOnClickListener(view -> startLocalHost());
        bootRetryButton.setOnClickListener(view -> startLocalHost());
        bootConnectButton.setOnClickListener(view -> {
            ServerStore.prefersLocalHost(this, false);
            showConnectPanel(null);
        });
        urlInput.setOnEditorActionListener((view, actionId, event) -> {
            connectFromInput();
            return true;
        });
    }

    private void applySystemBars() {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            window.setNavigationBarContrastEnforced(false);
        } else {
            int surface = getColor(R.color.dsh_surface);
            window.setStatusBarColor(surface);
            window.setNavigationBarColor(surface);
        }

        boolean dark = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int flags = window.getDecorView().getSystemUiVisibility();
        if (dark) {
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        window.getDecorView().setSystemUiVisibility(flags);
    }

    /** Keeps page content clear of the system bars and the on-screen keyboard. */
    private void applyWindowInsets() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.ime()
                    | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView() {
        if (webView == null) return;
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setUserAgentString(
                settings.getUserAgentString() + " DSHAndroid/" + BuildConfig.VERSION_NAME);

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(webView, true);

        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);
        webView.setBackgroundColor(getColor(R.color.dsh_surface));

        webView.addJavascriptInterface(new AndroidBridge(), JS_BRIDGE_NAME);
        webView.setWebViewClient(new HostClient());
        webView.setWebChromeClient(new HostChromeClient());
        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, length) ->
                withStoragePermission(() ->
                        Downloads.start(this, webView, url, userAgent, contentDisposition, mimeType)));
        webView.requestFocus();
    }

    private void restoreOrConnect(Bundle savedInstanceState) {
        if (applyDeepLink(getIntent())) return;
        if (savedInstanceState != null) {
            currentUrl = savedInstanceState.getString(STATE_CURRENT_URL);
            if (currentUrl == null || savedInstanceState.getBoolean(STATE_CONNECT_VISIBLE, false)) {
                showConnectPanel(currentUrl);
            } else if (savedInstanceState.getBoolean(STATE_ERROR_VISIBLE, false)) {
                showError(savedInstanceState.getString(STATE_ERROR_TEXT));
            } else {
                showWeb();
                webView.restoreState(savedInstanceState);
            }
            return;
        }
        if (ServerStore.prefersLocalHost(this)) {
            startLocalHost();
            return;
        }
        String stored = ServerStore.currentHost(this);
        if (stored != null) {
            connect(stored);
        } else {
            showConnectPanel(null);
        }
    }

    /** Starts the bundled Host and loads the Web UI it serves. */
    private void startLocalHost() {
        if (localHost == null) localHost = new LocalHost(this);
        if (!localHost.isSupported()) {
            ServerStore.prefersLocalHost(this, false);
            showBoot();
            showBootFailure(getString(R.string.local_host_unsupported));
            return;
        }
        ServerStore.prefersLocalHost(this, true);
        showBoot();
        if (localHost.isRunning() && currentUrl != null) {
            openLocalHost(currentUrl);
            return;
        }
        localHost.start(new LocalHost.Listener() {
            @Override
            public void onStarting(String status) {
                runOnUiThread(() -> {
                    if (bootPanel.getVisibility() == View.VISIBLE) bootStatus.setText(status);
                });
            }

            @Override
            public void onStarted(String url) {
                runOnUiThread(() -> {
                    if (bootPanel.getVisibility() == View.VISIBLE) openLocalHost(url);
                });
            }

            @Override
            public void onFailed(String detail) {
                Log.w(TAG, "Bundled Host did not start: " + detail);
                runOnUiThread(() -> {
                    if (bootPanel.getVisibility() == View.VISIBLE) showBootFailure(detail);
                });
            }
        });
    }

    private void openLocalHost(String url) {
        // The bundled Host picks a new port and token on every launch, so its URL is never a
        // useful recent entry; the local preference restores it instead.
        currentUrl = url;
        showWeb();
        webView.loadUrl(url);
    }

    private void showBoot() {
        closePopup();
        showAppBar(false);
        connectPanel.setVisibility(View.GONE);
        errorPanel.setVisibility(View.GONE);
        webView.setVisibility(View.GONE);
        bootPanel.setVisibility(View.VISIBLE);
        bootTitle.setText(R.string.boot_title_starting);
        bootProgress.setVisibility(View.VISIBLE);
        bootStatus.setVisibility(View.VISIBLE);
        bootStatus.setText(R.string.local_host_unpacking);
        bootRetryButton.setVisibility(View.GONE);
        bootConnectButton.setVisibility(View.GONE);
    }

    private void showBootFailure(String detail) {
        showAppBar(false);
        bootPanel.setVisibility(View.VISIBLE);
        webView.setVisibility(View.GONE);
        connectPanel.setVisibility(View.GONE);
        errorPanel.setVisibility(View.GONE);
        bootTitle.setText(R.string.boot_title_failed);
        bootProgress.setVisibility(View.GONE);
        bootStatus.setText(detail == null || detail.isEmpty()
                ? getString(R.string.error_body) : detail);
        bootRetryButton.setVisibility(View.VISIBLE);
        bootConnectButton.setVisibility(View.VISIBLE);
    }

    private boolean applyDeepLink(Intent intent) {
        if (intent == null || intent.getData() == null) return false;
        Uri data = intent.getData();
        if (!"dsh".equals(data.getScheme())) return false;
        String raw = data.getQueryParameter("url");
        String url = raw == null ? null : ServerUrls.normalize(raw);
        String host = data.getHost();
        if ("connect".equals(host)) {
            showConnectPanel(url);
            return true;
        }
        if ("open".equals(host) && url != null) {
            connect(url);
            return true;
        }
        return false;
    }

    private void connectFromInput() {
        String normalized = ServerUrls.normalize(urlInput.getText().toString());
        if (normalized == null) {
            urlInput.setError(getString(R.string.connect_invalid));
            return;
        }
        urlInput.setError(null);
        connect(normalized);
    }

    private void pasteLoginLink() {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            toast(getString(R.string.connect_clipboard_empty));
            return;
        }
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        String normalized = ServerUrls.normalize(text == null ? null : text.toString());
        if (normalized == null) {
            toast(getString(R.string.connect_clipboard_empty));
            return;
        }
        urlInput.setText(normalized);
        connect(normalized);
    }

    private void connect(String url) {
        currentUrl = url;
        ServerStore.remember(this, url);
        ServerStore.prefersLocalHost(this, false);
        showWeb();
        webView.loadUrl(url);
    }

    private void retryCurrentHost() {
        if (currentUrl == null) {
            showConnectPanel(null);
            return;
        }
        showWeb();
        webView.loadUrl(currentUrl);
    }

    private void navigateBack() {
        if (webView == null) return;
        if (webView.canGoBack()) {
            webView.goBack();
        } else {
            showConnectPanel(currentUrl);
        }
    }

    /**
     * Opens the child WebView a JavaScript {@code window.open} requested. The Host's browser sign-in
     * preopens a tab and navigates it to the authorization page; without a child view that tab is
     * dropped and the client is left on a blank screen.
     */
    private void openPopup(WebView.WebViewTransport transport) {
        closePopup();
        WebView popup = new WebView(this);
        WebSettings settings = popup.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setUserAgentString(webView.getSettings().getUserAgentString());
        CookieManager.getInstance().setAcceptThirdPartyCookies(popup, true);
        popup.setBackgroundColor(getColor(R.color.dsh_surface));
        popup.setWebViewClient(new PopupClient());
        popup.setWebChromeClient(new HostChromeClient());
        popup.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        popupContainer.addView(popup);
        popupView = popup;
        popupLayer.setVisibility(View.VISIBLE);
        popupTitle.setText(getString(R.string.popup_title));
        transport.setWebView(popup);
    }

    private void closePopup() {
        if (popupView != null) {
            popupContainer.removeView(popupView);
            popupView.destroy();
            popupView = null;
        }
        if (popupLayer != null) popupLayer.setVisibility(View.GONE);
    }

    /**
     * Shows the app bar. Back and refresh apply only while a page is loaded; the settings entry
     * stays reachable from the connect, boot, and error screens.
     *
     * @param pageActions whether the current screen has a loaded page to navigate
     */
    private void showAppBar(boolean pageActions) {
        appBar.setVisibility(View.VISIBLE);
        backButton.setVisibility(pageActions ? View.VISIBLE : View.GONE);
        refreshButton.setVisibility(pageActions ? View.VISIBLE : View.GONE);
    }

    private void showWeb() {
        showAppBar(true);
        connectPanel.setVisibility(View.GONE);
        bootPanel.setVisibility(View.GONE);
        errorPanel.setVisibility(View.GONE);
        webView.setVisibility(View.VISIBLE);
    }

    private void showConnectPanel(String prefill) {
        closePopup();
        showAppBar(false);
        errorPanel.setVisibility(View.GONE);
        bootPanel.setVisibility(View.GONE);
        webView.setVisibility(View.GONE);
        connectPanel.setVisibility(View.VISIBLE);
        if (prefill != null) urlInput.setText(prefill);
        renderRecentHosts();
        urlInput.clearFocus();
    }

    private void showError(String detail) {
        closePopup();
        showAppBar(false);
        connectPanel.setVisibility(View.GONE);
        bootPanel.setVisibility(View.GONE);
        webView.setVisibility(View.GONE);
        errorPanel.setVisibility(View.VISIBLE);
        StringBuilder message = new StringBuilder(getString(R.string.error_body));
        if (currentUrl != null) message.append("\n\n").append(currentUrl);
        if (detail != null && !detail.isEmpty()) message.append("\n").append(detail);
        errorMessage.setText(message);
    }

    private static boolean isLoopback(String url) {
        return url.startsWith("http://127.0.0.1") || url.startsWith("http://localhost")
                || url.startsWith("https://127.0.0.1") || url.startsWith("https://localhost");
    }

    private void renderRecentHosts() {
        recentList.removeAllViews();
        List<String> hosts = ServerStore.recent(this);
        hosts.removeIf(MainActivity::isLoopback);
        recentHeader.setVisibility(hosts.isEmpty() ? View.GONE : View.VISIBLE);
        for (String host : hosts) {
            recentList.addView(recentHostRow(host));
        }
    }

    @SuppressWarnings("deprecation")
    private View recentHostRow(String host) {
        TextView row = new TextView(this);
        row.setText(host);
        row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        row.setTextColor(getColor(R.color.dsh_text_primary));
        int padding = dp(12);
        row.setPadding(padding, padding, padding, padding);
        TypedValue background = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, background, true);
        row.setBackgroundResource(background.resourceId);
        row.setOnClickListener(view -> {
            urlInput.setText(host);
            connect(host);
        });
        row.setOnLongClickListener(view -> {
            confirmForgetHost(host);
            return true;
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        row.setLayoutParams(params);
        return row;
    }

    private void confirmForgetHost(String host) {
        new AlertDialog.Builder(this)
                .setTitle(host)
                .setMessage(R.string.connect_remove_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.connect_remove_confirm, (dialog, which) -> {
                    ServerStore.forget(this, host);
                    renderRecentHosts();
                })
                .show();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void withStoragePermission(Runnable action) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                || checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        == PackageManager.PERMISSION_GRANTED) {
            action.run();
            return;
        }
        pendingStorageAction = action;
        requestPermissions(
                new String[] {android.Manifest.permission.WRITE_EXTERNAL_STORAGE},
                REQUEST_STORAGE_PERMISSION);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private final class HostClient extends WebViewClient {

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return openExternallyIfNeeded(request.getUrl());
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            pageProgress.setVisibility(View.VISIBLE);
            pageProgress.setProgress(0);
            downloadBridgeInstalled = false;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            pageProgress.setVisibility(View.GONE);
            if (url != null && !url.startsWith("about:")) rendererCrashes = 0;
            installDownloadBridge();
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request,
                WebResourceError error) {
            if (request.isForMainFrame()) {
                pageProgress.setVisibility(View.GONE);
                showError(error.getDescription().toString());
            }
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            Log.w(TAG, "WebView renderer exited (crashed=" + detail.didCrash() + ")");
            long now = SystemClock.elapsedRealtime();
            rendererCrashes = now - lastRendererCrashAt < RENDERER_CRASH_WINDOW_MS
                    ? rendererCrashes + 1 : 1;
            lastRendererCrashAt = now;
            if (rendererCrashes >= RENDERER_CRASH_LIMIT) {
                replaceWebView(false);
                showError(getString(R.string.renderer_repeated));
                return true;
            }
            replaceWebView(true);
            return true;
        }
    }

    private void installDownloadBridge() {
        if (downloadBridgeInstalled || webView == null) return;
        downloadBridgeInstalled = true;
        StringBuilder script = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                getResources().openRawResource(R.raw.download_bridge), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                script.append(line).append('\n');
            }
        } catch (IOException unavailable) {
            Log.w(TAG, "Could not read the download bridge", unavailable);
            return;
        }
        webView.evaluateJavascript(script.toString(), null);
    }

    private boolean openExternallyIfNeeded(Uri uri) {
        String scheme = uri.getScheme();
        if (scheme == null) return false;
        switch (scheme) {
            case "http":
            case "https":
            case "about":
            case "blob":
            case "data":
            case "javascript":
                return false;
            default:
                openExternally(uri);
                return true;
        }
    }

    private void openExternally(Uri uri) {
        try {
            Intent intent;
            if ("intent".equals(uri.getScheme())) {
                intent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
                intent.addCategory(Intent.CATEGORY_BROWSABLE);
                intent.setComponent(null);
                intent.setSelector(null);
            } else {
                intent = new Intent(Intent.ACTION_VIEW, uri);
            }
            startActivity(intent);
        } catch (URISyntaxException | RuntimeException unavailable) {
            Log.w(TAG, "No application handles " + uri, unavailable);
        }
    }

    /** Navigation for the sign-in child window: same external-scheme rules, its own title. */
    private final class PopupClient extends WebViewClient {

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return openExternallyIfNeeded(request.getUrl());
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (view == popupView && url != null && !url.startsWith("about:")) {
                popupTitle.setText(url);
            }
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            Log.w(TAG, "popup renderer exited (crashed=" + detail.didCrash() + ")");
            if (view == popupView) closePopup();
            return true;
        }
    }

    private final class HostChromeClient extends WebChromeClient {

        @Override
        public void onProgressChanged(WebView view, int progress) {
            if (view != webView) return;
            pageProgress.setProgress(progress);
            pageProgress.setVisibility(progress >= 100 ? View.GONE : View.VISIBLE);
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture,
                Message resultMsg) {
            if (view == popupView) return false;
            if (!(resultMsg.obj instanceof WebView.WebViewTransport)) return false;
            openPopup((WebView.WebViewTransport) resultMsg.obj);
            resultMsg.sendToTarget();
            return true;
        }

        @Override
        public void onCloseWindow(WebView window) {
            if (window == popupView) closePopup();
        }

        @Override
        public boolean onConsoleMessage(ConsoleMessage message) {
            Log.d(TAG, "console [" + message.messageLevel().name().toLowerCase(Locale.ROOT) + "] "
                    + message.message() + " (" + message.sourceId() + ":" + message.lineNumber() + ")");
            return true;
        }

        @Override
        public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
            new AlertDialog.Builder(MainActivity.this)
                    .setMessage(message)
                    .setCancelable(false)
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> result.confirm())
                    .setOnDismissListener(dialog -> result.cancel())
                    .show();
            return true;
        }

        @Override
        public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
            new AlertDialog.Builder(MainActivity.this)
                    .setMessage(message)
                    .setCancelable(true)
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> result.confirm())
                    .setNegativeButton(android.R.string.cancel, (dialog, which) -> result.cancel())
                    .show();
            return true;
        }

        @Override
        public boolean onJsPrompt(WebView view, String url, String message, String defaultValue,
                JsPromptResult result) {
            final EditText input = new EditText(MainActivity.this);
            input.setText(defaultValue);
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(message)
                    .setView(input)
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> result.confirm(input.getText().toString()))
                    .setNegativeButton(android.R.string.cancel, (dialog, which) -> result.cancel())
                    .show();
            return true;
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                FileChooserParams params) {
            if (pendingFileChooser != null) pendingFileChooser.onReceiveValue(null);
            pendingFileChooser = callback;
            try {
                startActivityForResult(fileChooserIntent(params), REQUEST_FILE_CHOOSER);
            } catch (ActivityNotFoundException unavailable) {
                pendingFileChooser = null;
                callback.onReceiveValue(null);
                toast(getString(R.string.file_chooser_unavailable));
                return false;
            }
            return true;
        }

        @Override
        public void onPermissionRequest(PermissionRequest request) {
            List<String> missing = new ArrayList<>();
            for (String resource : request.getResources()) {
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)
                        && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                                != PackageManager.PERMISSION_GRANTED) {
                    missing.add(android.Manifest.permission.RECORD_AUDIO);
                }
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)
                        && checkSelfPermission(android.Manifest.permission.CAMERA)
                                != PackageManager.PERMISSION_GRANTED) {
                    missing.add(android.Manifest.permission.CAMERA);
                }
            }
            if (missing.isEmpty()) {
                request.grant(request.getResources());
                return;
            }
            pendingWebPermission = request;
            requestPermissions(missing.toArray(new String[0]), REQUEST_WEB_PERMISSIONS);
        }
    }

    private Intent fileChooserIntent(WebChromeClient.FileChooserParams params) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        String[] acceptTypes = params.getAcceptTypes();
        if (acceptTypes != null && acceptTypes.length > 0 && !acceptTypes[0].isEmpty()) {
            intent.setType(acceptTypes[0].contains("/") ? acceptTypes[0] : "*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, acceptTypes);
        } else {
            intent.setType("*/*");
        }
        if (params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        return intent;
    }

    @SuppressWarnings("deprecation")
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_FILE_CHOOSER) return;
        ValueCallback<Uri[]> callback = pendingFileChooser;
        pendingFileChooser = null;
        if (callback == null) return;
        if (resultCode != RESULT_OK || data == null) {
            callback.onReceiveValue(null);
            return;
        }
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int index = 0; index < clip.getItemCount(); index++) {
                uris.add(clip.getItemAt(index).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        callback.onReceiveValue(uris.isEmpty() ? null : uris.toArray(new Uri[0]));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
            int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_WEB_PERMISSIONS) {
            PermissionRequest request = pendingWebPermission;
            pendingWebPermission = null;
            if (request == null) return;
            boolean granted = grantResults.length > 0;
            for (int result : grantResults) {
                if (result != PackageManager.PERMISSION_GRANTED) granted = false;
            }
            if (granted) {
                request.grant(request.getResources());
            } else {
                request.deny();
                toast(getString(R.string.web_permission_denied));
            }
            return;
        }
        if (requestCode == REQUEST_STORAGE_PERMISSION) {
            Runnable action = pendingStorageAction;
            pendingStorageAction = null;
            if (action == null) return;
            if (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                action.run();
            } else {
                toast(getString(R.string.storage_permission_denied));
            }
        }
    }

    /**
     * Replaces a WebView whose renderer exited; a dead renderer cannot load again.
     *
     * @param reload whether to load the current page into the new WebView
     */
    private void replaceWebView(boolean reload) {
        ViewGroup parent = (ViewGroup) webView.getParent();
        int index = parent.indexOfChild(webView);
        parent.removeView(webView);
        webView.destroy();
        webView = new WebView(this);
        webView.setId(R.id.web_view);
        parent.addView(webView, index,
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        configureWebView();
        if (reload && currentUrl != null) {
            showWeb();
            webView.loadUrl(currentUrl);
        }
    }

    private final class AndroidBridge {

        @android.webkit.JavascriptInterface
        public void saveBase64(String fileName, String mimeType, String encoded) {
            final byte[] bytes = Downloads.decodeBase64(encoded);
            if (bytes == null) {
                runOnUiThread(() -> toast(getString(R.string.download_failed)));
                return;
            }
            runOnUiThread(() -> withStoragePermission(
                    () -> Downloads.saveBytes(MainActivity.this, fileName, mimeType, bytes)));
        }

        @android.webkit.JavascriptInterface
        public void reportError(String message) {
            Log.w(TAG, "Page download failed: " + message);
            runOnUiThread(() -> toast(getString(R.string.download_failed)));
        }
    }
}
