package ai.deepseek.dsh.android;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * Parses and canonicalizes the DSH Host address typed or pasted on the connect screen.
 *
 * <p>A bare host or IP address defaults to {@code http} and to the DSH Host's default port
 * {@value #DEFAULT_PORT}. An address that already names a scheme keeps its own default port, so
 * public HTTPS deployments and reverse proxies work without extra input.
 */
public final class ServerUrls {

    /** Port {@code dsh web} listens on unless its configuration overrides it. */
    public static final int DEFAULT_PORT = 3080;

    private static final int INVALID_PORT = Integer.MIN_VALUE;

    private ServerUrls() {}

    /**
     * Canonicalizes one user-entered address.
     *
     * @param input text typed or pasted by the user, possibly without a scheme
     * @return an absolute {@code http} or {@code https} URL, or {@code null} when the input is not a
     *     usable Host address
     */
    public static String normalize(String input) {
        if (input == null) return null;
        String value = input.trim();
        if (value.isEmpty() || containsWhitespace(value)) return null;
        if (!value.contains("://")) value = "http://" + value;

        final URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException invalid) {
            return null;
        }

        String scheme = uri.getScheme();
        if (scheme == null) return null;
        scheme = scheme.toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) return null;

        String host = uri.getHost();
        if (host == null || host.isEmpty()) return null;
        host = host.toLowerCase(Locale.ROOT);

        String rawAuthority = uri.getRawAuthority();
        if (rawAuthority == null) return null;
        int authorityPort = parseAuthorityPort(rawAuthority);
        if (authorityPort == INVALID_PORT) return null;
        int port = authorityPort;
        if (port == -1 && scheme.equals("http") && usesDshDefaultPort(host)) port = DEFAULT_PORT;

        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) path = "/";

        StringBuilder url = new StringBuilder(scheme).append("://");
        if (uri.getRawUserInfo() != null) url.append(uri.getRawUserInfo()).append('@');
        url.append(authorityHost(host));
        if (port != -1) url.append(':').append(port);
        url.append(path);
        if (uri.getRawQuery() != null) url.append('?').append(uri.getRawQuery());
        if (uri.getRawFragment() != null) url.append('#').append(uri.getRawFragment());
        return url.toString();
    }

    /**
     * Reads the port from a raw authority, including user info and bracketed IPv6 literals.
     *
     * <p>{@link URI#getPort()} reports {@code -1} for out-of-range digits, which would silently
     * replace an invalid port with the DSH default, so the authority is parsed here instead.
     */
    private static int parseAuthorityPort(String rawAuthority) {
        String hostPort = rawAuthority;
        int at = hostPort.lastIndexOf('@');
        if (at >= 0) hostPort = hostPort.substring(at + 1);

        if (hostPort.startsWith("[")) {
            int close = hostPort.indexOf(']');
            if (close < 0) return INVALID_PORT;
            String remainder = hostPort.substring(close + 1);
            if (remainder.isEmpty()) return -1;
            if (!remainder.startsWith(":")) return INVALID_PORT;
            return parsePortDigits(remainder.substring(1));
        }

        int colon = hostPort.lastIndexOf(':');
        if (colon < 0) return -1;
        return parsePortDigits(hostPort.substring(colon + 1));
    }

    private static int parsePortDigits(String digits) {
        if (digits.isEmpty()) return INVALID_PORT;
        int port = 0;
        for (int i = 0; i < digits.length(); i++) {
            char digit = digits.charAt(i);
            if (digit < '0' || digit > '9') return INVALID_PORT;
            port = port * 10 + (digit - '0');
            if (port > 65535) return INVALID_PORT;
        }
        return port < 1 ? INVALID_PORT : port;
    }

    /** Whether an address without a port most likely points at a local {@code dsh web} listener. */
    private static boolean usesDshDefaultPort(String host) {
        String value = host.toLowerCase(Locale.ROOT);
        if (value.equals("localhost") || value.equals("127.0.0.1") || value.equals("::1")
                || value.equals("[::1]")) {
            return true;
        }
        if (value.endsWith(".local") || value.indexOf('.') < 0) return true;
        return isIpv4(value);
    }

    private static boolean isIpv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return false;
            for (int i = 0; i < part.length(); i++) {
                if (!Character.isDigit(part.charAt(i))) return false;
            }
            if (Integer.parseInt(part) > 255) return false;
        }
        return true;
    }

    private static String authorityHost(String host) {
        if (host.indexOf(':') >= 0 && !host.startsWith("[")) return "[" + host + "]";
        return host;
    }

    private static boolean containsWhitespace(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) return true;
        }
        return false;
    }
}
