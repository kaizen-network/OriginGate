package io.github.origingate.core.lookup;

import com.google.gson.JsonObject;

import java.net.URI;
import io.github.origingate.core.net.HttpTransport;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * VPNDetection API. The fields used are in docs/providers.md.
 * The key goes in the X-Api-Key header and is optional. Without one, some answers have no {@code is_vpn}: when
 * nothing else is flagged, that is unknown, not clean, so it fails the lookup when the VPN check is wanted.
 */
public final class VpnDetectionProvider implements LookupProvider {
    public static final URI BASE_URL = URI.create("https://api.vpndetection.io/");
    private static final String LABEL = "VPNDetection";
    /** Tor is in every answer, the proxy types only in a paid plan's. */
    private static final String[] PROXY_FLAGS = {"is_tor", "is_resproxy", "is_dcproxy", "is_mobproxy", "is_ispproxy", "is_pubproxy"};
    private final HttpLookup http;
    private final String baseUrl;
    private final String key;
    private final boolean vpnCheck;
    private final Clock clock;

    /** {@code key} may be empty. {@code vpnCheck} is false when only the country is wanted. */
    public VpnDetectionProvider(HttpTransport http, URI baseUrl, String key, boolean vpnCheck, Duration requestTimeout, Clock clock,
                                String userAgent) {
        this.http = new HttpLookup(http, requestTimeout, userAgent, LABEL);
        this.baseUrl = HttpLookup.withSlash(baseUrl);
        this.key = key;
        this.vpnCheck = vpnCheck;
        this.clock = clock;
    }

    @Override public String name() { return "vpndetection"; }

    @Override public IpInfo lookup(String ip, Instant deadline) throws LookupException {
        Map<String, String> headers = key.isEmpty() ? io.github.origingate.core.util.Compat.map()
                : io.github.origingate.core.util.Compat.map("X-Api-Key", key);
        HttpLookup.Response response = http.get(URI.create(baseUrl + ip), headers);
        int code = response.status();
        if (code == 401 || code == 403 || code == 429) throw new KeyRejectedException("HTTP " + code);
        if (code != 200) throw new LookupException(LABEL + " answered HTTP " + code);
        return parse(ip, response.body(), vpnCheck, clock.instant());
    }

    /** Parses a response for {@code ip}. Public for fixture tests. */
    public static IpInfo parse(String ip, String body, boolean vpnCheck, Instant checkedAt) throws LookupException {
        JsonObject root = Json.parse(LABEL, body);
        if (Json.text(root, "ip") == null) throw new LookupException(LABEL + " response has no ip value");
        boolean proxy = false;
        for (String flag : PROXY_FLAGS) proxy |= Json.bool(root, flag);
        if (vpnCheck && !proxy && Json.text(root, "is_vpn") == null) {
            throw new LookupException(LABEL + " response has no is_vpn value"
                    + " (set lookup.vpndetection.api-key to get it in every answer)");
        }
        JsonObject location = Json.object(root, "location");
        JsonObject network = Json.object(root, "asn");
        String asn = Json.text(network, "asn");
        return new IpInfo(ip, Json.text(network, "name"), null, Json.text(Json.object(root, "vpn"), "provider_name"),
                Json.text(location, "city"), Json.text(location, "region"), Json.text(location, "country_name"),
                Json.text(location, "country"), asn == null || asn.equals("0") ? null : "AS" + asn,
                Json.bool(root, "is_vpn"), proxy, null, checkedAt);
    }
}
