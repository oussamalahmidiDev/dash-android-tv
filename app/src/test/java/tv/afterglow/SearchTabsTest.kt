package tv.afterglow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTabsTest {
    @Test
    fun doesNotShowTabsWhenQueryIsBlank() {
        assertFalse(shouldShowSearchFilterTabs("", hasResults = true))
        assertFalse(shouldShowSearchFilterTabs("   ", hasResults = true))
        assertFalse(shouldShowSearchFilterTabs("", hasResults = false))
    }

    @Test
    fun doesNotShowTabsWhenNoResults() {
        assertFalse(shouldShowSearchFilterTabs("matrix", hasResults = false))
    }

    @Test
    fun showsTabsWhenUserTypedAndHasResults() {
        assertTrue(shouldShowSearchFilterTabs("matrix", hasResults = true))
    }

    @Test
    fun gridKeyboardContainsFullAlphaNumericGridAndEditsQueryCleanly() {
        assertEquals(6, AppleTvAlphaGridRows.size)
        assertTrue(AppleTvAlphaGridRows.all { it.size == 6 })
        val allKeys = AppleTvAlphaGridRows.flatten()
        assertEquals(36, allKeys.size)
        assertTrue(('a'..'z').all { it.toString() in allKeys })
        assertTrue(('0'..'9').all { it.toString() in allKeys })

        assertEquals("", appendSearchKey("", " "))
        assertEquals("a", appendSearchKey("", "a"))
        assertEquals("a ", appendSearchKey("a", " "))
        assertEquals("a ", appendSearchKey("a ", " "))
        assertEquals("a", backspaceSearchQuery("a "))
        assertEquals("", backspaceSearchQuery(""))
    }
}
