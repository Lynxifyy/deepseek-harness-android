package ai.deepseek.dsh.android;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.List;

/** Covers the recent-Host list that the connect screen renders. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class ServerStoreTest {

    private Context context;

    @Before
    public void clearStoredHosts() {
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("dsh.hosts", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test
    public void firstHostBecomesCurrent() {
        assertNull(ServerStore.currentHost(context));
        ServerStore.remember(context, "http://10.0.0.5:3080/");
        assertEquals("http://10.0.0.5:3080/", ServerStore.currentHost(context));
        assertEquals(List.of("http://10.0.0.5:3080/"), ServerStore.recent(context));
    }

    @Test
    public void rememberingMovesHostToFrontWithoutDuplicates() {
        ServerStore.remember(context, "http://a:3080/");
        ServerStore.remember(context, "http://b:3080/");
        ServerStore.remember(context, "http://a:3080/");
        assertEquals(List.of("http://a:3080/", "http://b:3080/"), ServerStore.recent(context));
    }

    @Test
    public void recentListIsBounded() {
        for (int index = 0; index < 10; index++) {
            ServerStore.remember(context, "http://host" + index + ":3080/");
        }
        List<String> recent = ServerStore.recent(context);
        assertEquals(6, recent.size());
        assertEquals("http://host9:3080/", recent.get(0));
    }

    @Test
    public void forgetKeepsTheCurrentHost() {
        ServerStore.remember(context, "http://a:3080/");
        ServerStore.remember(context, "http://b:3080/");
        ServerStore.forget(context, "http://a:3080/");
        assertEquals(List.of("http://b:3080/"), ServerStore.recent(context));
        assertEquals("http://b:3080/", ServerStore.currentHost(context));
        assertTrue(ServerStore.recent(context).size() == 1);
    }
}
