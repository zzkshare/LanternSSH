package dev.lantern.browser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class ProfileTest {
    private static Mapping mapping(int localPort) {
        return new Mapping("面板", localPort, "localhost", 8080, false, "/");
    }

    private static Profile profile(Mapping... mappings) {
        return new Profile("home", "开发网", "bastion", 22, "test", Arrays.asList(mappings));
    }

    private static void invalid(Runnable check, String message) {
        try {
            check.run();
            fail("Expected validation error: " + message);
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains(message));
        }
    }

    @Test public void normalizesInputsAndFreezesMappings() {
        List<Mapping> mappings = new ArrayList<>();
        mappings.add(new Mapping(" 仪表盘 ", 0, " [2001:DB8::1] ", 443, true, "   "));
        Profile p = new Profile(" id ", " 公司 ", " SSH.Lan ", 22, " Alice ", mappings);
        mappings.clear();
        p.validate();
        assertEquals("id", p.id);
        assertEquals("公司", p.name);
        assertEquals("ssh.lan", p.host);
        assertEquals("Alice", p.username);
        assertEquals("仪表盘", p.mappings.get(0).name);
        assertEquals("2001:db8::1", p.mappings.get(0).host);
        assertEquals("/", p.mappings.get(0).path);
        assertTrue(p.mappings.get(0).https);
        try {
            p.mappings.clear();
            fail("Mappings must be immutable");
        } catch (UnsupportedOperationException expected) {
            assertEquals(1, p.mappings.size());
        }
    }

    @Test public void acceptsPrivateHostnamesAndLiteralsWithoutDns() {
        for (String host : Arrays.asList("my-server", "dev-01.test.lan", "internal.local.",
                "127.0.0.1", "10.1.2.255", "::1", "fd00::3", "[::ffff:192.168.1.1]")) {
            new Mapping("测试", 0, host, 80, false, "/").validate();
        }
    }

    @Test public void ipv6AliasesMatchInTheBrowserAndBridge() {
        assertEquals(Profile.hostKey("2001:0db8:0:0:0:0:0:1"), Profile.hostKey("[2001:db8::1]"));
        assertEquals("db.internal", Profile.hostKey("DB.Internal"));
    }

    @Test public void rejectsEntireUrlsAndMalformedHosts() {
        for (String host : Arrays.asList("", "http://intranet", "ssh://a:b@host", "a@b",
                "127.0.0.1:8080", "server:22", "[::1]:443", "host/a", "host?x", "host#frag",
                "host name", "foo..bar", "-bad.lan", "abc-", "a_b", "300.0.0.1", "127.1",
                "010.0.0.1", "192.168..1", "fe80::1%wlan0", ":::", "foo:bar", "1:2:3")) {
            invalid(() -> new Mapping("测试", 0, host, 80, false, "/").validate(), "主机");
            invalid(() -> new Profile("id", "测试", host, 22, "dev",
                    Collections.singletonList(mapping(0))).validate(), "SSH 主机");
        }
    }

    @Test public void keepsPathQueryAndFragmentButRejectsAlternateOrigins() {
        String path = "/看板/index.html?s=hello%20world#tab";
        Mapping m = new Mapping("测试", 0, "app", 80, false, " " + path + " ");
        m.validate();
        assertEquals(path, m.path);
        for (String bad : Arrays.asList("xyz", "file:///a", "//outside", "///outside", "/\\outside",
                "javascript:alert(1)", "https://outside", "/a b", "/bad%20%", "/bad\npath")) {
            invalid(() -> new Mapping("测试", 0, "app", 80, false, bad).validate(), "路径");
        }
    }

    @Test public void allowsMultipleAutoPortsButPreventsDuplicateBinds() {
        profile(mapping(0), mapping(1024), mapping(65535), mapping(0)).validate();
        invalid(() -> profile(mapping(8080), mapping(8080)).validate(), "8080 重复");
        for (int port : new int[]{-1, 1, 1023, 65536}) {
            invalid(() -> profile(mapping(0), mapping(port)).validate(), "映射 2 · 本地端口");
        }
    }

    @Test public void validatesSshAndDestinationPortRanges() {
        for (int port : new int[]{1, 65535}) {
            new Mapping("面板", 0, "app", port, false, "/").validate();
            new Profile("id", "测试", "ssh", port, "dev", Collections.singletonList(mapping(0))).validate();
        }
        for (int port : new int[]{-1, 0, 65536}) {
            invalid(() -> new Mapping("面板", 0, "app", port, false, "/").validate(), "目标端口");
            invalid(() -> new Profile("id", "测试", "ssh", port, "dev",
                    Collections.singletonList(mapping(0))).validate(), "SSH 端口");
        }
    }

    @Test public void requiresConnectionNameUserAndAtLeastOneMapping() {
        invalid(() -> profile().validate(), "至少");
        invalid(() -> new Mapping("bad\nname", 0, "host", 80, false, "/").validate(), "映射名称");
        invalid(() -> new Profile("id", " ", "ssh", 22, "demo", null).validate(), "连接名称");
        invalid(() -> new Profile("id", "测试", "ssh", 22, "  ", null).validate(), "用户名");
        invalid(() -> new Profile("id", "测试", "ssh", 22, "user\nroot", null).validate(), "控制字符");
    }

    @Test public void unnamedSitesAdoptOnlyTheFirstUsableTitleAndPreserveRoutes() {
        Mapping pending = new Mapping(" \u3000", 15443, "Dashboard.Lan", 8443, true, "/admin?view=1");
        profile(pending).validate();
        assertTrue(pending.autoName);
        assertEquals("Web · 8443", pending.name);
        Mapping named = pending.namedFromTitle(" \u202e开发\u2069  \r\n\t 控制台\u200f  ");
        assertFalse(named.autoName);
        assertEquals("开发 控制台", named.name);
        assertEquals(pending.host, named.host);
        assertEquals(pending.port, named.port);
        assertEquals(pending.localPort, named.localPort);
        assertEquals(pending.https, named.https);
        assertEquals(pending.path, named.path);
        assertSame(named, named.namedFromTitle("另一个页面"));
        Mapping manual = new Mapping("Web · 8080", 0, "app", 8080, false, "/");
        assertFalse(manual.autoName);
        assertSame(manual, manual.namedFromTitle("不要替换"));
    }

    @Test public void titleEligibilitySurvivesSaveAndLegacyNamesMigrateOnlyOnExactMatch() {
        assertTrue(Mapping.restore("Web · 8080", 0, "app", 8080, false, "/", null).autoName);
        assertFalse(Mapping.restore("Web · 8080", 0, "app", 8080, false, "/", false).autoName);
        assertTrue(Mapping.restore("Web · 8080", 0, "app", 8080, false, "/", true).autoName);
        assertFalse(Mapping.restore("Web · 80", 0, "app", 8080, false, "/", null).autoName);
        assertFalse(Mapping.restore("Web · 8080 ", 0, "app", 8080, false, "/", null).autoName);
        assertFalse(Mapping.restore("首页", 0, "app", 8080, false, "/", null).autoName);
    }

    @Test public void pendingNamesIgnoreUrlsAndUnsafeOrEmptyTitles() {
        Mapping pending = new Mapping("", 0, "app", 80, false, "/");
        for (String bad : Arrays.asList(null, "", " \n\u00a0", "\u2066\u2069", "\u0000", "a\u0007b",
                "\ud800", "APP", "about:blank", " HTTPS://app/ ", "http://app:80/a?q=x",
                "//app/home", "app:80", "app/home", "127.0.0.1:8080/", "chrome-error://chromewebdata/")) {
            assertSame(pending, pending.namedFromTitle(bad));
        }
        assertEquals("Status: OK", pending.namedFromTitle("Status: OK").name);
        assertEquals("CI/CD 控制台", pending.namedFromTitle("CI/CD 控制台").name);
    }

    @Test public void titlesAreLimitedByUnicodeCodePointWithoutBreakingSurrogatePairs() {
        Mapping pending = new Mapping("", 0, "app", 80, false, "/");
        String title = "🚀".repeat(63) + "🌍";
        assertEquals(title, pending.namedFromTitle(title + "abc").name);
        assertEquals("🚀".repeat(63), pending.namedFromTitle("🚀".repeat(63) + "  extra").name);
    }
}
