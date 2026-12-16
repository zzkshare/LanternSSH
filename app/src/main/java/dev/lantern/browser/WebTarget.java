package dev.lantern.browser;

import java.net.URI;
import java.net.URISyntaxException;

/** A user-visible HTTP(S) destination. No DNS or network requests are made here. */
final class WebTarget {
    final String host;
    final boolean https;
    final int port;
    final String origin;
    final String path;
    final String url;

    private WebTarget(URI parsed, boolean https) {
        this.https = https;
        host = Profile.normalizeHost(parsed.getHost());
        port = parsed.getPort() < 0 ? (https ? 443 : 80) : parsed.getPort();
        Profile.validateEndpoint(host, port, "目标");
        origin = origin(host, port, https);
        String base = parsed.getRawPath();
        path = base == null || base.isEmpty() ? "/" : base;
        if (path.startsWith("//")) throw new IllegalArgumentException("非站内路径");
        url = origin + path + (parsed.getRawQuery() == null ? "" : "?" + parsed.getRawQuery())
                + (parsed.getRawFragment() == null ? "" : "#" + parsed.getRawFragment());
    }

    static String origin(Mapping m) { return origin(m.host, m.port, m.https); }

    private static String origin(String host, int port, boolean https) {
        return (https ? "https://" : "http://") + (host.contains(":") ? "[" + host + "]" : host)
                + ":" + port;
    }

    static WebTarget parse(String raw) {
        if (raw == null || raw.indexOf('\\') >= 0) return null;
        try {
            URI u = new URI(raw);
            String scheme = u.getScheme();
            if (scheme == null || u.getHost() == null || u.getRawUserInfo() != null
                    || u.getRawAuthority().endsWith(":")) return null;
            boolean tls = "https".equalsIgnoreCase(scheme);
            if (!tls && !"http".equalsIgnoreCase(scheme)) return null;
            return new WebTarget(u, tls);
        } catch (URISyntaxException | IllegalArgumentException invalid) {
            return null;
        }
    }

    static WebTarget fromInput(String input, Mapping current) {
        String value = input.trim();
        if (value.startsWith("/") && !value.startsWith("//")) value = origin(current) + value;
        else if (value.matches("[0-9]{1,5}([/?#].*)?")) {
            String base = origin(current);
            value = base.substring(0, base.lastIndexOf(':') + 1) + value;
        } else if (value.matches("(?:[a-zA-Z0-9.-]+|\\[[0-9a-fA-F:.]+\\]):[0-9]+([/?#].*)?")) {
            value = (current.https ? "https://" : "http://") + value;
        }
        return parse(value);
    }

    Mapping mapping(String name, boolean resource) {
        // Keep tokens, redirects and fragments only in the current navigation, never in settings.
        return new Mapping(name, 0, host, port, https, resource ? "/" : path);
    }

    int match(Profile profile) { return match(profile, host, port, https); }

    static int match(Profile profile, String host, int port, boolean https) {
        String normalized = Profile.hostKey(host);
        for (int i = 0; i < profile.mappings.size(); i++) {
            Mapping m = profile.mappings.get(i);
            if (m.https == https && m.port == port && Profile.hostKey(m.host).equals(normalized)) return i;
        }
        return -1;
    }
}
