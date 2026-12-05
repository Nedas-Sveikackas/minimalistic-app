package lt.stillhome.detect

import org.junit.Assert.assertEquals
import org.junit.Test

class HostTest {
    private fun h(s: String) = Detectors.host(s)

    @Test fun stripsSchemeWwwPathAndQuery() = assertEquals("site.com", h("https://www.Site.com/x?y"))
    @Test fun stripsHttpAndMobilePrefix() = assertEquals("facebook.com", h("http://m.facebook.com/abc"))
    @Test fun uppercaseSchemeAndHost() = assertEquals("instagram.com", h("HTTPS://INSTAGRAM.COM/"))
    @Test fun queryWithoutPath() = assertEquals("site.com", h("site.com?q=1"))
    @Test fun wwwThenMobile() = assertEquals("site.com", h("www.m.site.com"))
    @Test fun keepsOtherSubdomains() = assertEquals("sub.site.com", h("sub.site.com/path/more"))
    @Test fun trimsSpaces() = assertEquals("x.com", h("  https://x.com/  "))
    @Test fun emptyAndBlank() { assertEquals("", h("")); assertEquals("", h("   ")) }
    @Test fun noDotStaysAsIs() = assertEquals("localhost", h("http://localhost/a"))
    @Test fun schemeOnly() = assertEquals("", h("https://"))
}
