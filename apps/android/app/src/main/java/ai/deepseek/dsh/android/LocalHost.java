package ai.deepseek.dsh.android;

import android.content.Context;
import android.os.Build;
import android.system.Os;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Runs the DeepSeek Harness Host on this device.
 *
 * <p>The Host is the same {@code dsh --profile web} process a computer runs: a Node runtime built
 * for Android and the published package closure ship inside the app, so no computer and no terminal
 * are involved. {@link #start} unpacks the JavaScript tree into app storage on first launch, spawns
 * the Host on a loopback port, and reports the URL the printed banner carries.
 */
public final class LocalHost {

    private static final String TAG = "DshAndroid";

    /** The ABIs the app ships a Host runtime for. */ 
    private static final String[] SHIPPED_ABIS = {"arm64-v8a", "x86_64"};

    /**
     * The first of this device's ABIs the bundled runtime supports.
     *
     * @return a shipped ABI the device can execute, or {@code null}
     */
    private static String runtimeAbi() {
        String[] supported = Build.SUPPORTED_ABIS;
        if (supported == null) return null;
        for (String deviceAbi : supported) {
            for (String shipped : SHIPPED_ABIS) {
                if (shipped.equals(deviceAbi)) return shipped;
            }
        }
        return null;
    }

    /** The ABI the bundled runtime is built for. */
    private static final String RUNTIME_ABI = runtimeAbi();

    /** Node entry point of the Host inside the unpacked tree. */
    static final String ENTRY = "node_modules/@deepseek-ai/dsh/lib/bin.js";

    /** The line the Host prints once its Web server is listening. */
    private static final Pattern BANNER = Pattern.compile("^dsh web: (https?://\\S+)$");

    private static final String RUNTIME_ASSET = "runtime/node_modules.zip";
    private static final String MANIFEST_ASSET = "runtime/manifest.json";
    static final String VERSION_MARKER_NAME = ".version";
    private static final String VERSION_MARKER = VERSION_MARKER_NAME;

    private static final long START_TIMEOUT_SECONDS = 600;

    /** Receives Host lifecycle events. Callbacks arrive on a background thread. */
    public interface Listener {
        /**
         * Reports unpack or startup progress.
         *
         * @param status human-readable progress text
         */
        void onStarting(String status);

        /**
         * Reports the URL the Host is serving.
         *
         * @param url absolute loopback URL including the access token
         */
        void onStarted(String url);

        /**
         * Reports a startup failure.
         *
         * @param detail the failure text, including the Host's last output when it produced any
         */
        void onFailed(String detail);
    }

    private final Context context;
    private Process process;
    private volatile boolean stopped;

    /**
     * @param context application context; the Host keeps no activity reference
     */
    public LocalHost(Context context) {
        this.context = context.getApplicationContext();
    }

    /**
     * Whether this device can run the bundled runtime.
     *
     * @return {@code true} when the app ships an executable for one of the device ABIs
     */
    public boolean isSupported() {
        return Arrays.asList(Build.SUPPORTED_ABIS).contains(RUNTIME_ABI);
    }

    /**
     * Starts the Host, unpacking the runtime first when this app version has not unpacked it yet.
     * Calling it while a Host is running has no effect.
     *
     * @param listener receives progress, the serving URL, or the failure detail
     */
    public void start(Listener listener) {
        if (process != null && process.isAlive()) return;
        process = null;
        stopped = false;
        Thread thread = new Thread(() -> run(listener), "dsh-host");
        thread.setDaemon(true);
        thread.start();
    }

    /** Stops the Host process. The next {@link #start} launches a fresh one. */
    public void stop() {
        stopped = true;
        Process running = process;
        process = null;
        if (running != null) running.destroy();
    }

    /**
     * Whether a Host process started by this instance is still alive.
     *
     * @return {@code true} while the Host runs
     */
    public boolean isRunning() {
        return process != null && process.isAlive();
    }

    /**
     * Resolves the directory the runtime tree unpacks into.
     *
     * @param context application context
     * @return the runtime directory; it may not exist yet
     */
    public static File runtimeDir(Context context) {
        return new File(context.getFilesDir(), "runtime");
    }

    /**
     * Resolves the directory the Host runs in, which is also the workspace root the client starts
     * from.
     *
     * @param context application context
     * @return the workspace directory
     */
    public static File workspaceDir(Context context) {
        return new File(context.getFilesDir(), "workspace");
    }

    /**
     * Reads the {@code dsh web:} banner the Host prints.
     *
     * @param line one output line
     * @return the serving URL, or {@code null} when the line is not the banner
     */
    static String parseHostUrl(String line) {
        Matcher matcher = BANNER.matcher(line);
        return matcher.matches() ? matcher.group(1) : null;
    }

    /**
     * Builds the environment the Host and the tools it spawns run with.
     *
     * <p>The bundled {@code bash} is reached through a symlink in the runtime {@code bin} directory,
     * and its libraries resolve through {@code LD_LIBRARY_PATH} because the loader cannot use the
     * executable's {@code $ORIGIN} once the binary is reached through that symlink.
     *
     * @param filesDir the app's private files directory
     * @param nativeLibDir the directory holding the bundled executables and libraries
     * @param timeZone the device time zone identifier
     * @return the complete child environment
     */
    static Map<String, String> buildEnvironment(File filesDir, String nativeLibDir, String timeZone) {
        Map<String, String> environment = new java.util.LinkedHashMap<>();
        environment.put("HOME", new File(filesDir, "home").getAbsolutePath());
        environment.put("TMPDIR", new File(filesDir, "tmp").getAbsolutePath());
        environment.put("PATH", new File(filesDir, "bin").getAbsolutePath()
                + File.pathSeparator + nativeLibDir
                + File.pathSeparator + "/system/bin"
                + File.pathSeparator + "/system/xbin");
        environment.put("LD_LIBRARY_PATH", nativeLibDir);
        environment.put("TZ", timeZone);
        environment.put("LANG", "C.UTF-8");
        // The Host runs as this app's user inside its private directory, so the file-effect
        // sandbox has nothing to confine and its native addon has no Android build.
        environment.put("DSH_PERMISSION_MODE", "danger-full-access");
        return environment;
    }

    private void run(Listener listener) {
        try {
            String version = runtimeVersion();
            File runtime = runtimeDir(context);
            if (!version.equals(readMarker(runtime))) {
                listener.onStarting(context.getString(R.string.local_host_unpacking));
                unpack(runtime, version);
            }
            File workspace = workspaceDir(context);
            if (!workspace.isDirectory() && !workspace.mkdirs()) {
                throw new IOException("cannot create " + workspace);
            }
            for (String directory : new String[] {"home", "tmp"}) {
                File created = new File(context.getFilesDir(), directory);
                if (!created.isDirectory() && !created.mkdirs()) throw new IOException("cannot create " + created);
            }
            // The workspace picker starts at HOME and the first-use Workspace resolves under
            // Documents; both must exist or the picker lists nothing and selection fails.
            File defaultWorkspace = new File(new File(context.getFilesDir(), "home"),
                    "Documents/deepseek-harness/default-workspace");
            if (!defaultWorkspace.isDirectory() && !defaultWorkspace.mkdirs()) {
                throw new IOException("cannot create " + defaultWorkspace);
            }
            linkBinaries();
            installUserDirsShim();

            listener.onStarting(context.getString(R.string.local_host_starting));
            launch(listener);
        } catch (IOException | JSONException failure) {
            if (!stopped) listener.onFailed(failure.getMessage() == null ? failure.toString() : failure.getMessage());
        }
    }

    private void launch(Listener listener) throws IOException {
        String nativeLibDir = context.getApplicationInfo().nativeLibraryDir;
        List<String> command = new ArrayList<>();
        command.add(new File(nativeLibDir, "libnode.so").getAbsolutePath());
        // The Host reads Node's internal module loader; the JS shim that replaces the unavailable
        // native addon needs the internals exposed.
        command.add("--expose-internals");
        command.add(new File(runtimeDir(context), ENTRY).getAbsolutePath());
        command.add("--profile");
        command.add("web");
        command.add("--no-open");
        command.add("--port");
        command.add("0");

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(workspaceDir(context));
        builder.redirectErrorStream(true);
        Map<String, String> environment = builder.environment();
        environment.putAll(buildEnvironment(context.getFilesDir(), nativeLibDir,
                java.util.TimeZone.getDefault().getID()));

        Process started = builder.start();
        process = started;
        Deque<String> tail = new ArrayDeque<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(START_TIMEOUT_SECONDS);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                if (stopped) return;
                Log.i(TAG, "host: " + line);
                String url = parseHostUrl(line.trim());
                if (url != null) {
                    listener.onStarted(url);
                    drain(reader);
                    return;
                }
                tail.addLast(line);
                while (tail.size() > 20) tail.removeFirst();
                if (System.nanoTime() > deadline) {
                    started.destroy();
                    process = null;
                    listener.onFailed(context.getString(R.string.local_host_timeout)
                            + "\n\n" + String.join("\n", tail));
                    return;
                }
            }
        }
        int exit;
        try {
            exit = started.waitFor();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        }
        process = null;
        if (!stopped) {
            listener.onFailed(context.getString(R.string.local_host_exited, exit)
                    + "\n\n" + String.join("\n", tail));
        }
    }

    /** Keeps reading after the banner so the Host never blocks on a full pipe. */
    private void drain(BufferedReader reader) {
        try {
            while (reader.readLine() != null) {
                if (stopped) return;
            }
        } catch (IOException closed) {
            Log.d(TAG, "host output closed", closed);
        }
    }

    /**
     * Links the bundled executables under the names the Host and its tools look up on {@code PATH}.
     * The files themselves must stay in the native library directory, the only place Android
     * executes them from.
     */
    private void linkBinaries() {
        File bin = new File(context.getFilesDir(), "bin");
        if (!bin.isDirectory() && !bin.mkdirs()) return;
        String nativeLibDir = context.getApplicationInfo().nativeLibraryDir;
        for (String[] entry : new String[][] {{"bash", "libbash.so"}, {"node", "libnode.so"}}) {
            File link = new File(bin, entry[0]);
            try {
                // A fresh install renames the APK directory, which leaves an existing symlink
                // dangling; recreate it. File.exists follows the target, so check the link itself.
                if (java.nio.file.Files.isSymbolicLink(link.toPath()) && !link.delete()) continue;
                if (link.exists()) continue;
                Os.symlink(new File(nativeLibDir, entry[1]).getAbsolutePath(), link.getAbsolutePath());
            } catch (Exception unavailable) {
                Log.w(TAG, "Could not link " + entry[0], unavailable);
            }
        }
    }

    /**
     * Installs a minimal {@code xdg-user-dir} DOCUMENTS provider, which the Host's first-use
     * Workspace lookup runs on Linux but no Android distribution ships.
     */
    private void installUserDirsShim() {
        File bin = new File(context.getFilesDir(), "bin");
        if (!bin.isDirectory() && !bin.mkdirs()) return;
        File shim = new File(bin, "xdg-user-dir");
        if (shim.exists()) return;
        String documents = new File(new File(context.getFilesDir(), "home"), "Documents").getAbsolutePath();
        String contents = "#!/system/bin/sh\n"
                + "if [ \"$1\" = DOCUMENTS ]; then\n"
                + "  printf '%s\\n' \"" + documents + "\"\n"
                + "fi\nexit 0\n";
        try (OutputStream out = new FileOutputStream(shim)) {
            out.write(contents.getBytes(StandardCharsets.UTF_8));
            if (!shim.setExecutable(true)) {
                Log.w(TAG, "Could not mark xdg-user-dir executable");
            }
        } catch (IOException unavailable) {
            Log.w(TAG, "Could not write xdg-user-dir", unavailable);
        }
    }

    private String runtimeVersion() throws IOException, JSONException {
        try (InputStream stream = context.getAssets().open(MANIFEST_ASSET)) {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int read; (read = stream.read(buffer)) > 0; ) bytes.write(buffer, 0, read);
            return new JSONObject(bytes.toString("UTF-8")).optString("version", "0");
        }
    }

    private static String readMarker(File runtime) {
        File marker = new File(runtime, VERSION_MARKER);
        if (!marker.isFile()) return "";
        try (InputStream stream = new FileInputStream(marker)) {
            byte[] bytes = new byte[(int) marker.length()];
            int read = stream.read(bytes);
            return new String(bytes, 0, Math.max(read, 0), StandardCharsets.UTF_8).trim();
        } catch (IOException unreadable) {
            return "";
        }
    }

    private void unpack(File runtime, String version) throws IOException {
        delete(runtime);
        if (!runtime.mkdirs()) throw new IOException("cannot create " + runtime);
        String root = runtime.getCanonicalPath();
        try (ZipInputStream zip = new ZipInputStream(context.getAssets().open(RUNTIME_ASSET))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                File target = new File(runtime, entry.getName());
                if (!target.getCanonicalPath().startsWith(root + File.separator)) {
                    throw new IOException("unsafe archive entry " + entry.getName());
                }
                if (entry.isDirectory()) {
                    if (!target.mkdirs() && !target.isDirectory()) throw new IOException("cannot create " + target);
                    continue;
                }
                File parent = target.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException("cannot create " + parent);
                }
                try (OutputStream out = new FileOutputStream(target)) {
                    byte[] buffer = new byte[64 * 1024];
                    for (int read; (read = zip.read(buffer)) > 0; ) out.write(buffer, 0, read);
                }
            }
        }
        try (OutputStream marker = new FileOutputStream(new File(runtime, VERSION_MARKER))) {
            marker.write(version.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) delete(child);
        }
        if (file.exists() && !file.delete()) Log.w(TAG, "Could not delete " + file);
    }
}
