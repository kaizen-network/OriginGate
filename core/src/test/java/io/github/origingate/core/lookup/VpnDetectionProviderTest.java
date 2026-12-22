package io.github.origingate.core.lookup;

import io.github.origingate.core.TestServer;
import io.github.origingate.core.TestServer.Reply;
import io.github.origingate.core.TestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import io.github.origingate.core.net.HttpTransport;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VpnDetectionProviderTest {
    private static final String IP = "203.0.113.7";
    private TestServer server;

    @AfterEach void stop() {
        if (server != null) server.close();
    }

    private static String vpn() throws IOException {
        try (InputStream input = VpnDetectionProviderTest.class.getResourceAsStream("/vpndetection/vpn-203.0.113.7.json")) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** The saved answer without its VPN flag, as some answers without a key are. */
    private static String withoutVpnFlag() throws IOException {
        String body = vpn().replaceFirst("\\s*\"is_vpn\": true,", "");
        assertFalse(body.contains("is_vpn"));
        return body;
    }

    private static IpInfo parse(String body, boolean vpnCheck) throws LookupException {
        return VpnDetectionProvider.parse(IP, body, vpnCheck, TestSupport.NOW);
    }

    private VpnDetectionProvider provider(String key, int status, String body) throws IOException {
        server = new TestServer(request -> Reply.text(status, body));
        return new VpnDetectionProvider(HttpTransport.newHttpClient(), server.uri("/"), key, true, Duration.ofSeconds(3),
                Clock.fixed(TestSupport.NOW, ZoneOffset.UTC), "OriginGate/test");
    }

    @Test void vpnAnswerIsRead() throws Exception {
        IpInfo info = parse(vpn(), true);
        assertTrue(info.vpn());
        assertFalse(info.proxy());
        assertEquals("AT", info.countryCode());
        assertEquals("Austria", info.country());
        assertEquals("M247 Europe SRL", info.provider());
        assertEquals("AS9009", info.asn());
        assertNull(info.operatorName());
        assertFalse(info.hosting());
        assertEquals(TestSupport.NOW, info.checkedAt());
    }

    @Test void torAndProxyFlagsAreProxies() throws Exception {
        IpInfo tor = parse(vpn().replace("\"is_vpn\": true", "\"is_vpn\": false").replace("\"is_tor\": false", "\"is_tor\": true"), true);
        assertFalse(tor.vpn());
        assertTrue(tor.proxy());
        assertTrue(parse(vpn().replace("\"is_vpn\": true", "\"is_vpn\": false, \"is_resproxy\": true"), true).proxy());
    }

    @Test void paidFieldsAreReadWhenPresent() throws Exception {
        IpInfo info = parse(vpn().replace("\"country\": \"AT\"", "\"region\": \"Vienna\", \"city\": \"Vienna\", \"country\": \"AT\"")
                .replace("\"relay\": {}", "\"relay\": {}, \"vpn\": {\"provider\": \"mullvad\", \"provider_name\": \"Mullvad\"}"), true);
        assertEquals("Mullvad", info.operatorName());
        assertEquals("Vienna", info.city());
        assertEquals("Vienna", info.region());
    }

    @Test void missingVpnFlagFailsTheVpnCheckButNotTheCountry() throws Exception {
        LookupException failure = assertThrows(LookupException.class, () -> parse(withoutVpnFlag(), true));
        assertTrue(failure.getMessage().contains("lookup.vpndetection.api-key"), failure.getMessage());
        assertFalse(failure instanceof KeyRejectedException, "the provider still answers other lookups");
        assertEquals("AT", parse(withoutVpnFlag(), false).countryCode());
        assertTrue(parse(withoutVpnFlag().replace("\"is_tor\": false", "\"is_tor\": true"), true).proxy(), "Tor is known without it");
    }

    @Test void oddResponsesFail() {
        assertThrows(LookupException.class, () -> parse("not json", true));
        assertThrows(LookupException.class, () -> parse("[]", true));
        assertThrows(LookupException.class, () -> parse("{\"error\":\"not a valid IP address\"}", false));
    }

    @Test void keyGoesInTheHeaderOnlyWhenSet() throws Exception {
        assertTrue(provider("key-one", 200, vpn()).lookup(IP, TestSupport.NO_DEADLINE).vpn());
        assertEquals("/" + IP, server.requests.get(0).uri().toString());
        assertEquals("key-one", server.requests.get(0).headers().getFirst("X-Api-Key"));
        server.close();
        provider("", 200, vpn()).lookup(IP, TestSupport.NO_DEADLINE);
        assertNull(server.requests.get(0).headers().getFirst("X-Api-Key"));
    }

    @Test void ipv6AddressReachesTheServerUnchanged() throws Exception {
        provider("", 200, vpn()).lookup("2001:db8::1", TestSupport.NO_DEADLINE);
        assertEquals("/2001:db8::1", server.requests.get(0).uri().getPath());
    }

    @Test void refusedKeyAndSpentQuotaPauseTheProvider() throws Exception {
        for (int status : new int[] {401, 403, 429}) {
            VpnDetectionProvider provider = provider("key-one", status, "{\"error\":\"refused\"}");
            assertThrows(KeyRejectedException.class, () -> provider.lookup(IP, TestSupport.NO_DEADLINE));
            server.close();
        }
        VpnDetectionProvider provider = provider("key-one", 500, "{}");
        LookupException failure = assertThrows(LookupException.class, () -> provider.lookup(IP, TestSupport.NO_DEADLINE));
        assertFalse(failure instanceof KeyRejectedException);
    }
}
