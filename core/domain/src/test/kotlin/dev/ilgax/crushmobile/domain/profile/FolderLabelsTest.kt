package dev.ilgax.crushmobile.domain.profile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FolderLabelsTest {
    @Test
    fun `unique names show only the last segment`() {
        val l = FolderLabels.of(listOf("/home/me/projects", "/srv/site/", "/"))
        assertEquals("projects", l["/home/me/projects"])
        assertEquals("site", l["/srv/site/"])
        assertEquals("/", l["/"])
    }

    @Test
    fun `equal names get just enough of the parent`() {
        val l = FolderLabels.of(listOf("/home/work/app", "/home/home/app", "/home/me/lib"))
        assertEquals("work/app", l["/home/work/app"])
        assertEquals("home/app", l["/home/home/app"])
        assertEquals("lib", l["/home/me/lib"])
    }

    @Test
    fun `deeper clashes go further up and the shorter path stops at its root`() {
        val l = FolderLabels.of(listOf("/a/x/app", "/b/x/app", "/x/app"))
        assertEquals("a/x/app", l["/a/x/app"])
        assertEquals("b/x/app", l["/b/x/app"])
        assertEquals("x/app", l["/x/app"])
    }
}
