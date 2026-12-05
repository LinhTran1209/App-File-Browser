package com.j2team.fileserver.feature.browser

import com.j2team.fileserver.core.model.RemoteResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SortRefreshPolicyTest {
    @Test
    fun everySortToggleCreatesANewScrollToTopRequest() {
        val first = nextSortRequest(SortRequest(ascending = true, generation = 0))
        val second = nextSortRequest(first)

        assertEquals(false, first.ascending)
        assertEquals(true, second.ascending)
        assertNotEquals(first.generation, second.generation)
        assertEquals(0, first.targetIndex)
        assertEquals(0, second.targetIndex)
    }

    @Test
    fun sortedByOptionSupportsNameSizeAndTypeWhileKeepingDirectoriesFirst() {
        val items = listOf(
            RemoteResource("beta.mp4", "/beta.mp4", isDirectory = false, size = 500),
            RemoteResource("docs", "/docs", isDirectory = true, size = 0),
            RemoteResource("alpha.jpg", "/alpha.jpg", isDirectory = false, size = 2000),
            RemoteResource("gamma.txt", "/gamma.txt", isDirectory = false, size = 100),
        )

        assertEquals(
            listOf("docs", "gamma.txt", "beta.mp4", "alpha.jpg"),
            items.sortedByOption(ResourceSortField.Size, ascending = true).map { it.name },
        )
        assertEquals(
            listOf("docs", "alpha.jpg", "beta.mp4", "gamma.txt"),
            items.sortedByOption(ResourceSortField.Size, ascending = false).map { it.name },
        )
        assertEquals(
            listOf("docs", "alpha.jpg", "beta.mp4", "gamma.txt"),
            items.sortedByOption(ResourceSortField.Type, ascending = true).map { it.name },
        )
    }
}
