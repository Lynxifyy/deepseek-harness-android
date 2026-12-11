package ai.deepseek.dsh.android;

/**
 * The hosted DSH instance the connect screen's Cloud button opens.
 *
 * <p>An empty {@link #URL} hides the button. The value is a deployment choice: point it at a
 * long-lived DSH Web deployment (including its login token or public entry) so a user can use the
 * agent canvas without running anything on a computer or on this device.
 */
final class CloudHost {

    /** Hosted DSH entry supplied at build time, or empty to hide the Cloud button. */
    static final String URL = BuildConfig.CLOUD_URL;

    private CloudHost() {}

    /**
     * Whether a hosted entry is configured.
     *
     * @return {@code true} when the Cloud button should be shown
     */
    static boolean isConfigured() {
        return !URL.isEmpty();
    }
}
