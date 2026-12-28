package com.bookwatch.shared

import com.bookwatch.shared.sync.Updates
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpdatesTest {
    @Test
    fun versionsAreComparedAsNumbers() {
        listOf("0.10.0" to "0.9.1", "1.0.0" to "1.0.0-rc2", "1.0.0-rc2" to "1.0.0-rc1", "v0.4.0" to "0.3.0", "0.4.0.1" to "0.4.0").forEach { (new, old) ->
            assertTrue(Updates.isNewer(new, old), "$new > $old"); assertFalse(Updates.isNewer(old, new), "$old < $new")
        }
        assertFalse(Updates.isNewer("0.4.0", "0.4.0")); assertFalse(Updates.isNewer("0.4", "0.4.0"))
    }

    /** The file people see has to be in the program, with something to say about every version. */
    @Test
    fun theChangelogIsBuiltIn() {
        val all = Updates.changelog(Updates::class.java.getResource(Updates.CHANGELOG)!!.readText())
        assertEquals("0.1.0", all.last().version)
        assertEquals(all, all.sortedWith { a, b -> if (a.version == b.version) 0 else if (Updates.isNewer(a.version, b.version)) -1 else 1 })
        all.forEach { r -> assertTrue(r.notes.isNotEmpty(), r.version); assertTrue(r.notes.none { it.startsWith("- ") || it.startsWith("#") || "`" in it }) }
    }

    @Test
    fun releasesAreReadFromGitHub() {
        fun release(tag: String, more: String = "", assets: String = "") = """{"tag_name":"$tag","html_url":"https://x/$tag","body":"## $tag\r\n\r\n- One\r\n- Two\r\n\r\nServer first.","draft":false,"prerelease":false$more,"assets":[$assets]}"""
        val json = "[" + listOf(
            release("v0.6.0").replace("\"draft\":false", "\"draft\":true"), release("v0.6.0-rc1").replace("\"prerelease\":false", "\"prerelease\":true"),
            release("v0.5.0", assets = """{"name":"notes.txt","browser_download_url":"https://x/n"},{"name":"bookwatch-0.5.0.apk","browser_download_url":"https://x/a.apk"}"""),
            release("v0.4.0"), release("v0.3.0").replace(Regex("\"body\":\".*?\","), "\"body\":null,"),
        ).joinToString(",") + "]"
        val all = Updates.releases(json)
        assertEquals(listOf("0.5.0", "0.4.0", "0.3.0"), all.map { it.version })
        assertEquals(listOf("One", "Two", "Server first."), all[0].notes)
        assertEquals("https://x/a.apk" to null, all[0].apk to all[1].apk)
        // Someone who skipped a version sees the news of both.
        assertEquals(listOf("0.5.0", "0.4.0"), Updates.newer(all, "0.3.0").map { it.version })
        assertEquals(emptyList(), Updates.newer(all, "0.5.0"))
    }
}
