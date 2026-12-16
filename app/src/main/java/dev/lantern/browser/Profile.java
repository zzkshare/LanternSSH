package dev.lantern.browser;

import java.net.URI;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Saved connection settings. Authentication secrets belong to a live session only. */
public final class Profile {
    public final String id;
    public final String name;
    public final String host;
    public final int port;
    public final String username;
    public final List<Mapping> mappings;

    public Profile(String id, String name, String host, int port, String username,
                   List<Mapping> mappings) {
        this.id = clean(id);
        this.name = clean(name);
        this.host = normalizeHost(host);
        this.port = port;
        this.username = clean(username);
        this.mappings = mappings == null ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(mappings));
    }

    public void validate() {
        requireText(id, "连接标识");
        requireText(name, "连接名称");
        validateEndpoint(host, port, "SSH");
        requireText(username, "SSH 用户名");
        if (mappings.isEmpty()) {
            throw new IllegalArgumentException("请至少添加一个端口映射");
        }
        Set<Integer> ports = new HashSet<>();
        for (int i = 0; i < mappings.size(); i++) {
            Mapping mapping = mappings.get(i);
            try {
                if (mapping == null) throw new IllegalArgumentException("缺少映射配置");
                mapping.validate();
                if (mapping.localPort != 0 && !ports.add(mapping.localPort)) {
                    throw new IllegalArgumentException("本地端口 " + mapping.localPort + " 重复，请更换或使用自动分配");
                }
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("映射 " + (i + 1) + " · " + e.getMessage(), e);
            }
        }
    }

    static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    static void requireText(String value, String label) {
        if (value.isEmpty()) throw new IllegalArgumentException("请填写" + label);
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                throw new IllegalArgumentException(label + "不能包含换行或控制字符");
            }
        }
    }

    static String normalizeHost(String input) {
        String host = clean(input).toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]") && host.indexOf(':') >= 0) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    static String hostKey(String input) {
        String host = normalizeHost(input);
        if (host.indexOf(':') < 0 || !host.matches("[0-9a-f:.]+")) return host;
        try {
            // Only numeric IPv6 literals enter this branch. No intranet DNS lookup.
            return InetAddress.getByName(host).getHostAddress();
        } catch (UnknownHostException invalid) {
            return host;
        }
    }

    static void validateEndpoint(String host, int port, String label) {
        String prefix = label.equals("SSH") ? "SSH " : label;
        requireText(host, prefix + "主机");
        if (!validHost(host)) {
            throw new IllegalArgumentException(prefix + "主机请填写主机名或 IP 地址，不含协议、端口和路径");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException(prefix + "端口应为 1 至 65535");
        }
    }

    private static final Pattern LABEL = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");

    // Validate literals without attempting to resolve intranet names on the phone.
    private static boolean validHost(String host) {
        if (host.indexOf(':') >= 0) {
            if (!host.matches("[0-9a-f:.]+")) return false;
            try {
                return new URI("http://[" + host + "]/").getHost() != null;
            } catch (URISyntaxException invalid) {
                return false;
            }
        }
        String dns = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
        if (dns.isEmpty() || dns.length() > 253) return false;
        String[] labels = dns.split("\\.", -1);
        if (dns.matches("[0-9.]+")) {
            if (labels.length != 4 || !dns.equals(host)) return false;
            for (String part : labels) {
                if (!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part) > 255) return false;
            }
            return true;
        }
        for (String label : labels) {
            if (!LABEL.matcher(label).matches()) return false;
        }
        return true;
    }
}
