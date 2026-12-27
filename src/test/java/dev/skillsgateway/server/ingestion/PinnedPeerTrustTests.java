package dev.skillsgateway.server.ingestion;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.InetAddress;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.List;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.Test;

class PinnedPeerTrustTests {

    /** The host resolved to a public address when checked, and to a local one when connected. */
    @Test
    void a_peer_that_was_not_checked_ends_the_handshake() throws Exception {
        PinnedPeerTrust trust =
                new PinnedPeerTrust(List.of(InetAddress.getByAddress(new byte[] {93, (byte) 184, 0, 1})));
        SSLSocket socket = mock(SSLSocket.class);
        when(socket.getInetAddress()).thenReturn(InetAddress.getLoopbackAddress());

        assertThatThrownBy(() -> trust.checkServerTrusted(new X509Certificate[0], "RSA", socket))
                .isInstanceOf(CertificateException.class)
                .hasMessageContaining("not checked");
    }
}
