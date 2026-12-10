package ai.deepseek.dsh.android;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.util.Map;

/** Pins how the bundled Host is launched: banner parsing and the child environment. */
public final class LocalHostTest {

    @Test
    public void bannerCarriesTheServingUrl() {
        assertEquals("http://127.0.0.1:4123/?token=abc",
                LocalHost.parseHostUrl("dsh web: http://127.0.0.1:4123/?token=abc"));
    }

    @Test
    public void otherOutputIsNotABanner() {
        assertNull(LocalHost.parseHostUrl("dsh: warning: 1 entry did not activate"));
        assertNull(LocalHost.parseHostUrl("dsh web: "));
        assertNull(LocalHost.parseHostUrl("prefix dsh web: http://127.0.0.1:1/"));
    }

    @Test
    public void environmentPointsAtTheBundledBinariesAndPrivateHome() {
        File files = new File("/data/user/0/ai.deepseek.dsh.android/files");
        Map<String, String> environment =
                LocalHost.buildEnvironment(files, "/data/app/lib/arm64", "Europe/Berlin");

        assertEquals("/data/user/0/ai.deepseek.dsh.android/files/home", environment.get("HOME"));
        assertEquals("/data/user/0/ai.deepseek.dsh.android/files/tmp", environment.get("TMPDIR"));
        assertEquals("/data/app/lib/arm64", environment.get("LD_LIBRARY_PATH"));
        assertEquals("Europe/Berlin", environment.get("TZ"));
        // The Host runs inside this app's private directory, so no file-effect sandbox applies.
        assertEquals("danger-full-access", environment.get("DSH_PERMISSION_MODE"));

        String[] path = environment.get("PATH").split(File.pathSeparator);
        assertEquals("/data/user/0/ai.deepseek.dsh.android/files/bin", path[0]);
        assertEquals("/data/app/lib/arm64", path[1]);
        assertTrue(environment.get("PATH").contains("/system/bin"));
    }
}
