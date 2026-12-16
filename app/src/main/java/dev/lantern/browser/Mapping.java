package dev.lantern.browser;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;

/** One local forward. A zero local port lets the OS choose a free port at bind time. */
public final class Mapping {
    public final String name;
    public final boolean autoName;
    public final int localPort;
    public final String host;
    public final int port;
    public final boolean https;
    public final String path;

    public Mapping(String name, int localPort, String host, int port, boolean https, String path) {
        String label = Profile.clean(name);
        this.autoName = label.codePoints().allMatch(Mapping::space);
        this.name = autoName ? placeholder(port) : label;
        this.localPort = localPort;
        this.host = Profile.normalizeHost(host);
        this.port = port;
        this.https = https;
        String trimmed = Profile.clean(path);
        this.path = trimmed.isEmpty() ? "/" : trimmed;
    }

    private static String placeholder(int port) { return "Web · " + port; }

    static Mapping restore(String name, int localPort, String host, int port, boolean https,
                           String path, Boolean autoName) {
        // Only legacy records without a flag need the old editor's placeholder heuristic.
        boolean pending = autoName == null ? placeholder(port).equals(name) : autoName;
        return new Mapping(pending ? "" : name, localPort, host, port, https, path);
    }

    private static boolean space(int cp) {
        return Character.isWhitespace(cp) || Character.isSpaceChar(cp);
    }

    // WebView may supply a URL as the title while a document is loading.
    private static final Pattern ADDRESS = Pattern.compile(
            "(?i)^(?:[a-z][a-z0-9+.-]*://|(?:https?|about|data|blob|file|javascript|mailto):|/|www\\."
                    + "|(?:\\[[0-9a-f:.]+\\]|[a-z0-9.-]+):[0-9]+(?:[/?#]|$)"
                    + "|[a-z0-9.-]+\\.[a-z0-9-]+[/?#])");

    private boolean isSiteAddress(String value) {
        String address = host.indexOf(':') == -1 ? host : "[" + host + "]";
        int n = address.length();
        return value.regionMatches(true, 0, address, 0, n)
                && (value.length() == n || "/?#".indexOf(value.charAt(n)) >= 0);
    }

    public Mapping namedFromTitle(String title) {
        if (!autoName || title == null) return this;
        StringBuilder label = new StringBuilder();
        boolean gap = false;
        int count = 0;
        for (int i = 0; i < title.length() && count < 64;) {
            int cp = title.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.getType(cp) == Character.FORMAT) continue; // Includes bidi overrides.
            if (space(cp)) {
                gap = count > 0;
                continue;
            }
            if (Character.isISOControl(cp) || Character.getType(cp) == Character.SURROGATE) return this;
            if (gap) {
                if (count == 63) break;
                label.append(' ');
                count++;
                gap = false;
            }
            label.appendCodePoint(cp);
            count++;
        }
        String candidate = label.toString();
        if (candidate.isEmpty() || ADDRESS.matcher(candidate).find() || isSiteAddress(candidate)) {
            return this;
        }
        return new Mapping(candidate, localPort, host, port, https, path);
    }

    public void validate() {
        Profile.requireText(name, "映射名称");
        Profile.validateEndpoint(host, port, "目标");
        if (localPort != 0 && (localPort < 1024 || localPort > 65535)) {
            throw new IllegalArgumentException("本地端口应为 1024 至 65535，填 0 自动分配");
        }
        // Only a path, query and fragment may be appended to the mapped origin.
        if (!path.startsWith("/") || path.startsWith("//") || path.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("网页路径须以单个 / 开头，例如 /dashboard");
        }
        try {
            new URI(path);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("网页路径格式有误，空格请写为 %20", e);
        }
    }
}
