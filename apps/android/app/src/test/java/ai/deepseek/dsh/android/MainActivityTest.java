package ai.deepseek.dsh.android;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

/** Exercises the native shell: first-run connect screen, address entry, and deep links. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class MainActivityTest {

    @Test
    public void firstLaunchStartsTheBundledHost() {
        try (ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.setup().get();
            assertEquals(View.VISIBLE, activity.findViewById(R.id.boot_panel).getVisibility());
            assertEquals(View.GONE, activity.findViewById(R.id.web_view).getVisibility());
            assertEquals(View.GONE, activity.findViewById(R.id.connect_panel).getVisibility());
        }
    }

    @Test
    public void choosingAComputerShowsConnectPanel() {
        ServerStore.prefersLocalHost(RuntimeEnvironment.getApplication(), false);
        try (ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.setup().get();
            assertEquals(View.VISIBLE, activity.findViewById(R.id.connect_panel).getVisibility());
            assertEquals(View.GONE, activity.findViewById(R.id.web_view).getVisibility());
        }
    }

    @Test
    public void runOnThisDeviceButtonReturnsToTheBootPanel() {
        ServerStore.prefersLocalHost(RuntimeEnvironment.getApplication(), false);
        try (ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.setup().get();
            activity.findViewById(R.id.run_local_button).performClick();
            assertEquals(View.VISIBLE, activity.findViewById(R.id.boot_panel).getVisibility());
            assertEquals(View.GONE, activity.findViewById(R.id.connect_panel).getVisibility());
        }
    }

    @Test
    public void typedAddressLoadsCanonicalUrl() {
        ServerStore.prefersLocalHost(RuntimeEnvironment.getApplication(), false);
        try (ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.setup().get();
            EditText input = activity.findViewById(R.id.url_input);
            Button connect = activity.findViewById(R.id.connect_button);
            input.setText("192.168.1.10");
            connect.performClick();

            WebView webView = activity.findViewById(R.id.web_view);
            assertEquals("http://192.168.1.10:3080/",
                    Shadows.shadowOf(webView).getLastLoadedUrl());
            assertEquals(View.VISIBLE, webView.getVisibility());
            assertEquals(View.GONE, activity.findViewById(R.id.connect_panel).getVisibility());
            assertEquals("http://192.168.1.10:3080/", ServerStore.currentHost(activity));
        }
    }

    @Test
    public void deepLinkOpensHostDirectly() {
        ServerStore.prefersLocalHost(RuntimeEnvironment.getApplication(), false);
        Intent intent = new Intent(Intent.ACTION_VIEW,
                Uri.parse("dsh://open?url=http%3A%2F%2F10.0.0.5%3A4000%2F"));
        try (ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class, intent)) {
            MainActivity activity = controller.setup().get();
            WebView webView = activity.findViewById(R.id.web_view);
            assertEquals("http://10.0.0.5:4000/", Shadows.shadowOf(webView).getLastLoadedUrl());
            assertEquals(View.GONE, activity.findViewById(R.id.connect_panel).getVisibility());
        }
    }

    @Test
    public void backOnConnectScreenFinishesActivity() {
        ServerStore.prefersLocalHost(RuntimeEnvironment.getApplication(), false);
        try (ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.setup().get();
            activity.onBackPressed();
            assertTrue(activity.isFinishing());
        }
    }

    @Test
    public void backWhileTheHostStartsKeepsTheActivityOpen() {
        try (ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.setup().get();
            activity.onBackPressed();
            assertTrue(!activity.isFinishing());
        }
    }
}
