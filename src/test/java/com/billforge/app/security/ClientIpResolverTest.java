package com.billforge.app.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The login limiter must not let a direct client choose its own bucket with a
 * spoofed forwarding header. Only a configured trusted proxy may supply it.
 */
@DisplayName("ClientIpResolver trusted proxy handling")
class ClientIpResolverTest {

    @Test
    @DisplayName("direct client: X-Forwarded-For is ignored")
    void directClient_ignoresForwardedHeader() {
        ClientIpResolver resolver = new ClientIpResolver("");
        MockHttpServletRequest request = request("203.0.113.10", "198.51.100.99");

        assertEquals("203.0.113.10", resolver.resolve(request));
    }

    @Test
    @DisplayName("trusted proxy: first X-Forwarded-For entry is the client")
    void trustedProxy_usesFirstForwardedEntry() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.1");
        MockHttpServletRequest request = request("10.0.0.1", "198.51.100.7, 10.0.0.1");

        assertEquals("198.51.100.7", resolver.resolve(request));
    }

    @Test
    @DisplayName("trusted CIDR range: forwarded header is accepted")
    void trustedCidr_acceptsForwardedHeader() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.0/8, 192.168.1.5");
        MockHttpServletRequest request = request("10.42.7.9", "198.51.100.8");

        assertEquals("198.51.100.8", resolver.resolve(request));
    }

    @Test
    @DisplayName("trusted proxy: X-Real-IP is the fallback")
    void trustedProxy_usesRealIpFallback() {
        ClientIpResolver resolver = new ClientIpResolver("192.168.1.5");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("192.168.1.5");
        request.addHeader("X-Real-IP", "198.51.100.9");

        assertEquals("198.51.100.9", resolver.resolve(request));
    }

    @Test
    @DisplayName("untrusted peer cannot spoof X-Real-IP")
    void untrustedPeer_ignoresRealIp() {
        ClientIpResolver resolver = new ClientIpResolver("10.0.0.0/8");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.4");
        request.addHeader("X-Real-IP", "198.51.100.9");

        assertEquals("203.0.113.4", resolver.resolve(request));
    }

    @Test
    @DisplayName("invalid configuration entries are ignored safely")
    void invalidTrustedProxyEntries_ignored() {
        ClientIpResolver resolver = new ClientIpResolver("not-an-ip, 10.0.0.0/99, 10.0.0.1");
        MockHttpServletRequest request = request("10.0.0.1", "198.51.100.10");

        assertEquals("198.51.100.10", resolver.resolve(request));
    }

    private MockHttpServletRequest request(String remoteAddr, String forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        request.addHeader("X-Forwarded-For", forwardedFor);
        return request;
    }
}
