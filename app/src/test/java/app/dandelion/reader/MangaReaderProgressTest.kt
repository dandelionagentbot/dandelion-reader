package app.dandelion.reader

import app.dandelion.reader.reader.VisibleWebtoonRow
import app.dandelion.reader.reader.WebtoonRowMeta
import app.dandelion.reader.reader.evaluateWebtoonViewport
import org.junit.Assert.*
import org.junit.Test

class MangaReaderProgressTest {

    private fun buildSingleChapterRows(
        chapterId: String,
        pageCount: Int,
        readyPages: Set<Int> = (0 until pageCount).toSet(),
    ): List<WebtoonRowMeta> = buildList {
        add(WebtoonRowMeta()) // StartBoundary (index 0)
        for (p in 0 until pageCount) {
            add(
                WebtoonRowMeta(
                    chapterId = chapterId,
                    pageIndex = p,
                    chapterPageCount = pageCount,
                    isLastRowOfChapter = p == pageCount - 1,
                    isPageReady = p in readyPages,
                ),
            )
        }
        add(WebtoonRowMeta(isEndBoundary = true)) // EndBoundary (index pageCount + 1)
    }

    @Test
    fun lastChapterWithManySmallImagesCompletesAtBottomEvenWhenFirstVisibleIsFarFromLastPage() {
        // 40 tiny images (200px tall each) in a 2200px viewport.
        // At the very bottom, pages 30..39 + EndBoundary (200px) are all visible simultaneously,
        // so firstVisibleIndex is page 30 (row 31), NOT page 39 (row 40).
        val rows = buildSingleChapterRows("ch-last", pageCount = 40)
        val visible = buildList {
            var y = 0
            for (rowIdx in 31..40) {
                add(VisibleWebtoonRow(index = rowIdx, offset = y, size = 200))
                y += 200
            }
            add(VisibleWebtoonRow(index = 41, offset = y, size = 200)) // EndBoundary
        }

        val progress = evaluateWebtoonViewport(
            rows = rows,
            loadedChapterOrder = listOf("ch-last"),
            visibleRows = visible,
            firstVisibleIndex = 31,
            viewportStartOffset = 0,
            viewportEndOffset = 2200,
            canScrollForward = false,
            hasUserScrolled = true,
            hasMoreStreamChapters = false,
            loadingNextChapter = false,
            hasNextChapterError = false,
        )

        assertNotNull(progress)
        assertEquals("ch-last", progress!!.activeChapterId)
        assertEquals(39, progress.activePageIndex)
        assertEquals(39, progress.visiblePageRangeEnd)
        assertEquals(listOf("ch-last"), progress.completedChapterIds)
        assertFalse(progress.shouldPreloadNext)
    }

    @Test
    fun lastChapterWithSmallImagesCompletesWhenLastImageBottomEntersViewportBeforeEndBoundary() {
        // User scrolled until the last small image (page 39) is fully on screen,
        // even before scrolling the "No next chapter" footer into view (canScrollForward = true).
        val rows = buildSingleChapterRows("ch-last", pageCount = 40)
        val visible = buildList {
            var y = 0
            for (rowIdx in 30..40) {
                add(VisibleWebtoonRow(index = rowIdx, offset = y, size = 200))
                y += 200
            }
        }

        val progress = evaluateWebtoonViewport(
            rows = rows,
            loadedChapterOrder = listOf("ch-last"),
            visibleRows = visible,
            firstVisibleIndex = 30,
            viewportStartOffset = 0,
            viewportEndOffset = 2200,
            canScrollForward = true,
            hasUserScrolled = true,
            hasMoreStreamChapters = false,
            loadingNextChapter = false,
            hasNextChapterError = false,
        )

        assertNotNull(progress)
        assertEquals(listOf("ch-last"), progress!!.completedChapterIds)
        assertEquals(39, progress.activePageIndex)
    }

    @Test
    fun tallLastPagePeekingSlightlyAtBottomDoesNotMarkChapterCompletedPrematurely() {
        // 3 tall images (1800px each) in a 2200px viewport.
        // Page 1 occupies 200..2000; Page 2 (last page) only peeks 200px (11%) at 2000..3800.
        val rows = buildSingleChapterRows("ch-last", pageCount = 3)
        val visible = listOf(
            VisibleWebtoonRow(index = 2, offset = 200, size = 1800), // Page 1
            VisibleWebtoonRow(index = 3, offset = 2000, size = 1800), // Page 2 peeking 200px
        )

        val progress = evaluateWebtoonViewport(
            rows = rows,
            loadedChapterOrder = listOf("ch-last"),
            visibleRows = visible,
            firstVisibleIndex = 2,
            viewportStartOffset = 0,
            viewportEndOffset = 2200,
            canScrollForward = true,
            hasUserScrolled = true,
            hasMoreStreamChapters = false,
            loadingNextChapter = false,
            hasNextChapterError = false,
        )

        assertNotNull(progress)
        assertEquals(1, progress!!.activePageIndex)
        assertEquals(2, progress.visiblePageRangeEnd) // Still prefetches Page 2!
        assertTrue("Must not complete when only 11% of tall last image peeks", progress.completedChapterIds.isEmpty())
    }

    @Test
    fun unloadedMultiPageChapterAtInitialOpenDoesNotCompleteBeforeLoadingOrScrolling() {
        // Short 2-page chapter whose pages are still unloaded placeholders on initial open.
        val rows = buildSingleChapterRows("ch-short", pageCount = 2, readyPages = emptySet())
        val visible = listOf(
            VisibleWebtoonRow(index = 1, offset = 0, size = 800),
            VisibleWebtoonRow(index = 2, offset = 800, size = 800),
            VisibleWebtoonRow(index = 3, offset = 1600, size = 200),
        )

        val progress = evaluateWebtoonViewport(
            rows = rows,
            loadedChapterOrder = listOf("ch-short"),
            visibleRows = visible,
            firstVisibleIndex = 1,
            viewportStartOffset = 0,
            viewportEndOffset = 2200,
            canScrollForward = false,
            hasUserScrolled = false,
            hasMoreStreamChapters = false,
            loadingNextChapter = false,
            hasNextChapterError = false,
        )

        assertNotNull(progress)
        assertTrue(progress!!.completedChapterIds.isEmpty())

        // Once the last page finishes loading (isReady = true), the full short chapter on screen completes.
        val readyRows = buildSingleChapterRows("ch-short", pageCount = 2, readyPages = setOf(0, 1))
        val readyProgress = evaluateWebtoonViewport(
            rows = readyRows,
            loadedChapterOrder = listOf("ch-short"),
            visibleRows = visible,
            firstVisibleIndex = 1,
            viewportStartOffset = 0,
            viewportEndOffset = 2200,
            canScrollForward = false,
            hasUserScrolled = false,
            hasMoreStreamChapters = false,
            loadingNextChapter = false,
            hasNextChapterError = false,
        )
        assertEquals(listOf("ch-short"), readyProgress!!.completedChapterIds)
        assertEquals(1, readyProgress.activePageIndex)
    }

    @Test
    fun midChapterPrefetchRangeCoversAllSmallVisiblePagesAndTriggersNextChapterPreload() {
        // 15 small images; pages 5..12 are all visible on screen at once (only 2 pages left!).
        val rows = buildSingleChapterRows("ch-1", pageCount = 15)
        val visible = (6..13).mapIndexed { i, rowIdx ->
            VisibleWebtoonRow(index = rowIdx, offset = i * 250, size = 250)
        }

        val progress = evaluateWebtoonViewport(
            rows = rows,
            loadedChapterOrder = listOf("ch-1"),
            visibleRows = visible,
            firstVisibleIndex = 6,
            viewportStartOffset = 0,
            viewportEndOffset = 2000,
            canScrollForward = true,
            hasUserScrolled = true,
            hasMoreStreamChapters = true,
            loadingNextChapter = false,
            hasNextChapterError = false,
        )

        assertNotNull(progress)
        assertEquals(5, progress!!.activePageIndex)
        assertEquals(12, progress.visiblePageRangeEnd)
        assertTrue(progress.completedChapterIds.isEmpty())
        assertTrue("Should trigger next chapter preload when bottom visible page is within 3 pages of end", progress.shouldPreloadNext)
    }

    @Test
    fun multiChapterStreamMarksPreviousChapterCompletedWhenDividerAppears() {
        // Ch 1 (3 small pages) + Divider(Ch 2) + Ch 2 (10 pages)
        val rows = buildList {
            add(WebtoonRowMeta()) // 0: StartBoundary
            for (p in 0..2) {
                add(WebtoonRowMeta("ch-1", p, 3, isLastRowOfChapter = p == 2, isPageReady = true))
            }
            add(WebtoonRowMeta(dividerNextChapterId = "ch-2")) // 4: Divider
            for (p in 0..9) {
                add(WebtoonRowMeta("ch-2", p, 10, isLastRowOfChapter = p == 9, isPageReady = true))
            }
            add(WebtoonRowMeta(isEndBoundary = true)) // 15: EndBoundary
        }

        // Viewport shows Ch 1 pages 1..2, Divider(Ch 2), and Ch 2 pages 0..2.
        val visible = listOf(
            VisibleWebtoonRow(2, 0, 300),
            VisibleWebtoonRow(3, 300, 300),
            VisibleWebtoonRow(4, 600, 200),
            VisibleWebtoonRow(5, 800, 500),
            VisibleWebtoonRow(6, 1300, 500),
        )

        val progress = evaluateWebtoonViewport(
            rows = rows,
            loadedChapterOrder = listOf("ch-1", "ch-2"),
            visibleRows = visible,
            firstVisibleIndex = 2,
            viewportStartOffset = 0,
            viewportEndOffset = 1800,
            canScrollForward = true,
            hasUserScrolled = true,
            hasMoreStreamChapters = false,
            loadingNextChapter = false,
            hasNextChapterError = false,
        )

        assertNotNull(progress)
        assertEquals(listOf("ch-1"), progress!!.completedChapterIds)
        assertEquals("ch-1", progress.activeChapterId)
    }
}
