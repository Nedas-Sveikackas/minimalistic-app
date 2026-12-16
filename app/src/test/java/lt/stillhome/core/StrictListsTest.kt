package lt.stillhome.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The filter's rules with made-up lists. */
class StrictListsTest {
    private val sample = """
        # comment
        [words]
        badword softone softtwo
        [soft]
        softone softtwo
        [hosts]
        badhost |edge.
        [strong]
        badword
        [search]
        badword softone
        [with]
        pics
    """.trimIndent()

    @Test fun parsesSections() {
        val l = Strict.parse(sample)
        assertEquals(setOf("badword", "softone", "softtwo"), l.words)
        assertEquals(listOf("badhost", "|edge."), l.hosts)
    }
    @Test fun emptyFileFindsNothing() {
        Strict.load("")
        assertNull(Strict.urlBlocked("badhost.com"))
        assertFalse(Strict.adultText("badword"))
    }
    @Test fun rules() {
        Strict.load(sample)
        assertTrue(Strict.adultText("a badword here"))
        assertFalse(Strict.adultText("only softone"))                 // a soft word alone passes
        assertTrue(Strict.adultText("softone and softtwo"))           // two soft words count
        assertNotNull(Strict.urlBlocked("www.badhost.net"))
        assertNotNull(Strict.urlBlocked("edge.com"))
        assertNull(Strict.urlBlocked("knowledge.com"))                // "|" = must start a name part
        assertNotNull(Strict.urlBlocked("softone pics"))              // typed search
        assertNull(Strict.urlBlocked("normal search"))
        assertNotNull(Strict.urlBlocked("m.tiktok.com/@x"))
        assertNull(Strict.urlBlocked(""))
    }
    @Test fun softSearchAloneIsOk() { Strict.load(sample); assertNull(Strict.urlBlocked("softone mole rat")) }
    @Test fun softSearchWithCompanionBlocks() { Strict.load(sample); assertNotNull(Strict.urlBlocked("softone pics")) }
    @Test fun hardSearchBlocks() { Strict.load(sample); assertNotNull(Strict.urlBlocked("badword thing")) }
    @Test fun dnsHostFromFile() = assertEquals("dns.example.org", Strict.parse("[dns]\ndns.example.org\n").dns)
    @Test fun noDnsSectionMeansNone() = assertNull(Strict.parse("[words]\nbadword\n").dns)
}
