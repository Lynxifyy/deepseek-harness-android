package ai.deepseek.dsh.android;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.MimeTypeMap;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.util.Locale;

/** Sends page downloads to Android's DownloadManager and saves in-page blobs to Downloads. */
final class Downloads {

    private static final String TAG = "DshDownloads";
    private static final int MAX_NAME_LENGTH = 120;

    private Downloads() {}

    /**
     * Handles a link the page asked to download.
     *
     * @param activity host activity, used for services, resources, and toasts
     * @param webView page that owns blob and data URLs
     * @param url download target
     * @param userAgent user agent reported for the request
     * @param contentDisposition raw {@code Content-Disposition} header, possibly empty
     * @param mimeType response MIME type, possibly empty
     */
    static void start(Activity activity, WebView webView, String url, String userAgent,
            String contentDisposition, String mimeType) {
        String name = resolveFileName(url, contentDisposition, mimeType);
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            saveInPageData(activity, webView, url, name, mimeType);
            return;
        }

        try {
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            if (mimeType != null && !mimeType.isEmpty()) request.setMimeType(mimeType);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) request.addRequestHeader("Cookie", cookie);
            if (userAgent != null) request.addRequestHeader("User-Agent", userAgent);
            request.setTitle(name);
            request.setDescription(activity.getString(R.string.download_description));
            request.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);

            DownloadManager manager =
                    (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
            if (manager == null) throw new IllegalStateException("DownloadManager unavailable");
            manager.enqueue(request);
            toast(activity, activity.getString(R.string.download_started, name));
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not enqueue download", failure);
            toast(activity, activity.getString(R.string.download_failed));
        }
    }

    /**
     * Saves bytes produced by page JavaScript, such as a blob or data URL.
     *
     * @param activity host activity
     * @param fileName proposed display name
     * @param mimeType content type
     * @param bytes file contents
     * @return the saved file name, or {@code null} when saving failed
     */
    static String saveBytes(Activity activity, String fileName, String mimeType, byte[] bytes) {
        String name = sanitizeFileName(fileName, mimeType);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveToMediaStore(activity, name, mimeType, bytes);
            } else {
                saveToPublicDownloads(name, bytes);
            }
            toast(activity, activity.getString(R.string.download_saved, name));
            return name;
        } catch (IOException | RuntimeException failure) {
            Log.w(TAG, "Could not save download", failure);
            toast(activity, activity.getString(R.string.download_failed));
            return null;
        }
    }

    /**
     * Decodes one base64 payload from the page bridge.
     *
     * @param encoded base64 text without a data URL prefix
     * @return decoded bytes, or {@code null} when the payload is malformed
     */
    static byte[] decodeBase64(String encoded) {
        try {
            return Base64.decode(encoded, Base64.DEFAULT);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static void saveInPageData(Activity activity, WebView webView, String url, String name,
            String mimeType) {
        String script = "(async function(){try{"
                + "const response=await fetch(" + JSONObject.quote(url) + ");"
                + "if(!response.ok)throw new Error('HTTP '+response.status);"
                + "const blob=await response.blob();"
                + "const reader=new FileReader();"
                + "reader.onload=function(){const text=String(reader.result);"
                + "const comma=text.indexOf(',');"
                + "window.DshAndroid.saveBase64(" + JSONObject.quote(name) + ","
                + JSONObject.quote(mimeType == null ? "" : mimeType) + ",text.slice(comma+1));};"
                + "reader.onerror=function(){window.DshAndroid.reportError('read failed');};"
                + "reader.readAsDataURL(blob);"
                + "}catch(error){window.DshAndroid.reportError(String(error&&error.message||error));}})();";
        webView.evaluateJavascript(script, null);
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private static void saveToMediaStore(Activity activity, String name, String mimeType,
            byte[] bytes) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE,
                mimeType == null || mimeType.isEmpty() ? "application/octet-stream" : mimeType);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        ContentResolver resolver = activity.getContentResolver();
        Uri target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (target == null) throw new IOException("MediaStore refused the download");
        try (OutputStream stream = resolver.openOutputStream(target)) {
            if (stream == null) throw new IOException("MediaStore returned no stream");
            stream.write(bytes);
        }
        values.clear();
        values.put(MediaStore.MediaColumns.IS_PENDING, 0);
        resolver.update(target, values, null, null);
    }

    @SuppressWarnings("deprecation")
    private static void saveToPublicDownloads(String name, byte[] bytes) throws IOException {
        File directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IOException("Downloads directory is unavailable");
        }
        File target = uniqueFile(directory, name);
        try (FileOutputStream stream = new FileOutputStream(target)) {
            stream.write(bytes);
        }
    }

    private static File uniqueFile(File directory, String name) {
        File candidate = new File(directory, name);
        if (!candidate.exists()) return candidate;
        String stem = name;
        String extension = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            stem = name.substring(0, dot);
            extension = name.substring(dot);
        }
        for (int index = 1; index < 1000; index++) {
            candidate = new File(directory, stem + " (" + index + ")" + extension);
            if (!candidate.exists()) return candidate;
        }
        return new File(directory, System.currentTimeMillis() + "-" + name);
    }

    private static String resolveFileName(String url, String contentDisposition, String mimeType) {
        String name = parseContentDisposition(contentDisposition);
        if (name == null || name.isEmpty()) name = lastPathSegment(url);
        return sanitizeFileName(name, mimeType);
    }

    private static String lastPathSegment(String url) {
        try {
            String path = Uri.parse(url).getLastPathSegment();
            if (path == null || path.isEmpty()) return null;
            return URLDecoder.decode(path, "UTF-8");
        } catch (IOException | RuntimeException invalid) {
            return null;
        }
    }

    private static String parseContentDisposition(String header) {
        if (header == null || header.isEmpty()) return null;
        String lower = header.toLowerCase(Locale.ROOT);
        int extended = lower.indexOf("filename*=");
        if (extended >= 0) {
            String value = headerValue(header, extended + "filename*=".length());
            int separator = value.indexOf("''");
            if (separator >= 0) {
                String charset = value.substring(0, separator);
                String encoded = value.substring(separator + 2);
                try {
                    return URLDecoder.decode(encoded, charset.isEmpty() ? "UTF-8" : charset);
                } catch (IOException | RuntimeException invalid) {
                    return encoded;
                }
            }
            return value;
        }
        int plain = lower.indexOf("filename=");
        if (plain < 0) return null;
        return headerValue(header, plain + "filename=".length());
    }

    private static String headerValue(String header, int start) {
        String value = header.substring(start).trim();
        int semicolon = value.indexOf(';');
        if (semicolon >= 0) value = value.substring(0, semicolon).trim();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static String sanitizeFileName(String name, String mimeType) {
        String value = name == null ? "" : name.trim();
        value = value.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        while (value.startsWith(".")) value = value.substring(1);
        if (value.isEmpty()) value = "download";
        if (!hasExtension(value)) {
            String extension = mimeType == null ? null
                    : MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType);
            if (extension != null && !extension.isEmpty()) value = value + "." + extension;
        }
        if (value.length() > MAX_NAME_LENGTH) {
            String extension = "";
            int dot = value.lastIndexOf('.');
            if (dot > 0 && value.length() - dot <= 12) extension = value.substring(dot);
            value = value.substring(0, MAX_NAME_LENGTH - extension.length()) + extension;
        }
        return value;
    }

    private static boolean hasExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 && dot < name.length() - 1;
    }

    private static void toast(Activity activity, String message) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
    }
}
