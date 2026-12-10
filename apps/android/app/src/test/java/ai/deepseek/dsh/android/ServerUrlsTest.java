package ai.deepseek.dsh.android;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** Pins how typed or pasted Host addresses become the URL the WebView loads. */
public final class ServerUrlsTest {

    @Test
    public void bareIpv4GetsHttpAndDshPort() {
        assertEquals("http://192.168.1.10:3080/", ServerUrls.normalize("192.168.1.10"));
    }

    @Test
    public void bareIpv4WithPortKeepsPort() {
        assertEquals("http://192.168.1.10:4000/", ServerUrls.normalize("192.168.1.10:4000"));
    }

    @Test
    public void bareLocalhostGetsDshPort() {
        assertEquals("http://localhost:3080/", ServerUrls.normalize("localhost"));
    }

    @Test
    public void bareSingleLabelHostGetsDshPort() {
        assertEquals("http://my-nas:3080/", ServerUrls.normalize("my-nas"));
    }

    @Test
    public void bareLocalDomainGetsDshPort() {
        assertEquals("http://my-nas.local:3080/", ServerUrls.normalize("my-nas.local"));
    }

    @Test
    public void publicHostKeepsSchemeDefaultPort() {
        assertEquals("http://dsh.example.com/", ServerUrls.normalize("dsh.example.com"));
    }

    @Test
    public void httpsDeploymentKeepsTls() {
        assertEquals("https://dsh.example.com/", ServerUrls.normalize("https://dsh.example.com"));
    }

    @Test
    public void explicitHttpPortIsPreserved() {
        assertEquals("http://192.168.1.10:3080/", ServerUrls.normalize("http://192.168.1.10:3080"));
    }

    @Test
    public void loginLinkKeepsQueryAndFragment() {
        assertEquals("http://192.168.1.5:3080/?login=qr#token-123",
                ServerUrls.normalize("http://192.168.1.5:3080/?login=qr#token-123"));
    }

    @Test
    public void reverseProxyPathIsPreserved() {
        assertEquals("https://example.com/dsh?token=abc",
                ServerUrls.normalize("https://example.com/dsh?token=abc"));
    }

    @Test
    public void surroundingWhitespaceIsTrimmed() {
        assertEquals("http://10.0.0.5:3080/", ServerUrls.normalize("  http://10.0.0.5:3080  "));
    }

    @Test
    public void hostCaseIsCanonicalized() {
        assertEquals("http://myhost.example.com:3080/",
                ServerUrls.normalize("HTTP://MYHOST.example.com:3080"));
    }

    @Test
    public void ipv6LiteralIsBracketed() {
        assertEquals("http://[::1]:3080/", ServerUrls.normalize("[::1]:3080"));
    }

    @Test
    public void ipv6UrlKeepsBrackets() {
        assertEquals("http://[fe80::1]:3080/", ServerUrls.normalize("http://[fe80::1]:3080/"));
    }

    @Test
    public void credentialsArePreserved() {
        assertEquals("http://user:pass@host:3080/",
                ServerUrls.normalize("http://user:pass@host:3080/"));
    }

    @Test
    public void unsupportedSchemeIsRejected() {
        assertNull(ServerUrls.normalize("ftp://example.com"));
        assertNull(ServerUrls.normalize("javascript://alert(1)"));
    }

    @Test
    public void blankInputIsRejected() {
        assertNull(ServerUrls.normalize(null));
        assertNull(ServerUrls.normalize(""));
        assertNull(ServerUrls.normalize("   "));
    }

    @Test
    public void missingHostIsRejected() {
        assertNull(ServerUrls.normalize("http://"));
        assertNull(ServerUrls.normalize("http:///path"));
    }

    @Test
    public void invalidPortIsRejected() {
        assertNull(ServerUrls.normalize("http://host:99999"));
        assertNull(ServerUrls.normalize("http://host:"));
        assertNull(ServerUrls.normalize("http://host:0"));
        assertNull(ServerUrls.normalize("http://host:12x"));
    }

    @Test
    public void embeddedWhitespaceIsRejected() {
        assertNull(ServerUrls.normalize("http://exa mple.com"));
    }
}
