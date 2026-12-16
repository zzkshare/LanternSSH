package dev.lantern.browser;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.*;

public final class WebTargetTest {
    private final Mapping root = new Mapping("home", 0, "lab.internal", 8443, true, "/home");

    @Test public void addressesResolveRelativeToCurrentSiteWithoutUsingLocalForward() {
        assertEquals("https://lab.internal:8080/", WebTarget.fromInput("8080", root).url);
        assertEquals("https://lab.internal:9000/api", WebTarget.fromInput("9000/api", root).url);
        assertEquals("https://lab.internal:8443/path", WebTarget.fromInput("/path", root).url);
        assertEquals("https://dev:8080/", WebTarget.fromInput("dev:8080", root).url);
        assertEquals("http://lab.internal:80/", WebTarget.fromInput("http://LAB.INTERNAL", root).url);
        Mapping ipv6 = new Mapping("ipv6", 0, "::1", 80, false, "/");
        assertEquals("http://[::1]:8123/a", WebTarget.fromInput("8123/a", ipv6).url);
    }

    @Test public void queryAndFragmentOnlyUsedForNavigation() {
        String url = "https://lab.internal:9000/a%20b?secret=not-stored#settings";
        WebTarget target = WebTarget.parse(url);
        assertEquals(url, target.url);
        Mapping added = target.mapping("", false);
        assertEquals("/a%20b", added.path);
        assertEquals(0, added.localPort);
        assertEquals(9000, added.port);
        assertTrue(added.https);
        assertTrue(added.autoName);
        assertEquals("/", target.mapping("api", true).path);
        assertFalse(target.mapping("api", false).autoName);
    }

    @Test public void originUsesHostPortAndProtocolOnly() {
        Profile p = new Profile("test","dev","ssh",22,"test", Arrays.asList(root,
                new Mapping("IPv6", 0,"::1",80,false,"/")));
        assertEquals(0, WebTarget.parse("https://LAB.INTERNAL:8443/something").match(p));
        assertEquals(1, WebTarget.parse("http://[0:0:0:0:0:0:0:1]/a").match(p));
        assertEquals(-1, WebTarget.parse("http://lab.internal:8443/").match(p));
        assertEquals(-1, WebTarget.parse("https://lab.internal:8444/").match(p));
    }

    @Test public void refusesMalformedEndpointsAndOtherSchemes() {
        for (String invalid : new String[]{"", "http://host:", "http://user:pass@host:80",
                "javascript:alert(1)", "file:///var/www", "about:blank", "data:text/plain,test",
                "https://:8899", "0", "65536", "host:-1", "http://host:80\\@other",
                "//other/path", "http://host:70000", "http://host:0", "http://host/path a"}) {
            assertNull(invalid, WebTarget.fromInput(invalid, root));
        }
    }
}
