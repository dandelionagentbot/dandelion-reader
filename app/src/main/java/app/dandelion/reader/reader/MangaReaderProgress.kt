package app.dandelion.reader.reader

/**
 * Pure, UI-independent metadata for a row inside the Webtoon vertical stream,
 * used by [evaluateWebtoonViewport] to determine the active page, prefetch range,
 * and chapter completion even when chapters are split into many small images.
 */
internal data class WebtoonRowMeta(
    val chapterId: String? = null,
    val pageIndex: Int? = null,
    val chapterPageCount: Int = 0,
    val isLastRowOfChapter: Boolean = false,
    val isPageReady: Boolean = false,
    val isEndBoundary: Boolean = false,
    val dividerNextChapterId: String? = null,
)

internal data class VisibleWebtoonRow(
    val index: Int,
    val offset: Int,
    val size: Int,
)

internal data class WebtoonViewportProgress(
    val activeChapterId: String,
    val activePageIndex: Int,
    val visiblePageRangeEnd: Int,
    val completedChapterIds: List<String>,
    val shouldPreloadNext: Boolean,
)

internal fun evaluateWebtoonViewport(
    rows: List<WebtoonRowMeta>,
    loadedChapterOrder: List<String>,
    visibleRows: List<VisibleWebtoonRow>,
    firstVisibleIndex: Int,
    viewportStartOffset: Int,
    viewportEndOffset: Int,
    canScrollForward: Boolean,
    hasUserScrolled: Boolean,
    hasMoreStreamChapters: Boolean,
    loadingNextChapter: Boolean,
    hasNextChapterError: Boolean,
    bottomTolerancePx: Int = 24,
): WebtoonViewportProgress? {
    if (rows.isEmpty() || visibleRows.isEmpty() || loadedChapterOrder.isEmpty()) return null

    val visibleByIndex = HashMap<Int, VisibleWebtoonRow>(visibleRows.size * 2)
    for (vis in visibleRows) visibleByIndex[vis.index] = vis

    val lastVisibleIndex = visibleRows.maxOf { it.index }.coerceAtMost(rows.lastIndex)
    val endBoundaryVisible = visibleRows.any { rows.getOrNull(it.index)?.isEndBoundary == true }
    val atStreamBottom = !canScrollForward

    // Map each loaded chapter to the row index of its final slice / placeholder.
    val lastRowIdxByChapter = LinkedHashMap<String, Int>(loadedChapterOrder.size)
    val lastRowMetaByChapter = HashMap<String, WebtoonRowMeta>(loadedChapterOrder.size)
    for (idx in rows.indices) {
        val meta = rows[idx]
        if (meta.chapterId != null && meta.isLastRowOfChapter) {
            lastRowIdxByChapter[meta.chapterId] = idx
            lastRowMetaByChapter[meta.chapterId] = meta
        }
    }

    val lastLoadedChapterId = loadedChapterOrder.lastOrNull()
    val completed = ArrayList<String>()

    for ((chapterOrderIdx, chapterId) in loadedChapterOrder.withIndex()) {
        val lastRowIdx = lastRowIdxByChapter[chapterId] ?: continue
        val lastMeta = lastRowMetaByChapter[chapterId] ?: continue
        val allowCompletionWithoutReady = lastMeta.isPageReady || lastMeta.chapterPageCount <= 1 || hasUserScrolled

        // 1. Entire chapter has scrolled above the viewport.
        if (firstVisibleIndex > lastRowIdx) {
            completed += chapterId
            continue
        }

        // 2. The divider for the following chapter is already visible below this chapter.
        val nextLoadedChapterId = loadedChapterOrder.getOrNull(chapterOrderIdx + 1)
        val dividerVisible = nextLoadedChapterId != null && visibleRows.any { vis ->
            val m = rows.getOrNull(vis.index)
            m?.dividerNextChapterId == nextLoadedChapterId && vis.index > lastRowIdx
        }
        if (dividerVisible && allowCompletionWithoutReady) {
            completed += chapterId
            continue
        }

        val lastVis = visibleByIndex[lastRowIdx]
        val isFinalLoadedBlock = chapterId == lastLoadedChapterId

        // 3. For the final loaded chapter, hitting EndBoundary or the absolute bottom of the list completes it.
        if (isFinalLoadedBlock && (endBoundaryVisible || atStreamBottom) && allowCompletionWithoutReady) {
            completed += chapterId
            continue
        }

        // 4. The final slice of the chapter's last page is visible and its bottom is within the viewport
        //    (or at least 65% of that final slice is visible on screen). For multi-page chapters, require
        //    either user scrolling or all earlier pages being above/visible so a fast-loading final page
        //    cannot auto-complete an unscrolled chapter while earlier pages are still placeholders.
        val allowRule4 = allowCompletionWithoutReady && (hasUserScrolled || lastMeta.chapterPageCount <= 1 || firstVisibleIndex >= lastRowIdx)
        if (lastVis != null && allowRule4) {
            val itemTop = lastVis.offset
            val itemBottom = lastVis.offset + lastVis.size
            val visibleTop = maxOf(itemTop, viewportStartOffset)
            val visibleBottom = minOf(itemBottom, viewportEndOffset)
            val visiblePx = (visibleBottom - visibleTop).coerceAtLeast(0)
            val bottomReached = itemBottom <= viewportEndOffset + bottomTolerancePx
            val mostlyVisible = lastVis.size > 0 && visiblePx.toFloat() / lastVis.size.toFloat() >= 0.65f
            if (bottomReached || mostlyVisible) {
                completed += chapterId
            }
        }
    }

    // Determine visible page rows in reading order.
    val visiblePageRows = visibleRows
        .sortedBy { it.index }
        .mapNotNull { vis ->
            val meta = rows.getOrNull(vis.index)
            if (meta?.chapterId != null && meta.pageIndex != null) vis to meta else null
        }

    val isAtEndOfFinalChapter = !hasMoreStreamChapters &&
        lastLoadedChapterId != null &&
        lastLoadedChapterId in completed &&
        (endBoundaryVisible || atStreamBottom || visiblePageRows.any { it.second.chapterId == lastLoadedChapterId })

    val (activeChapterId, activePageIndex) = if (isAtEndOfFinalChapter) {
        val finalId = lastLoadedChapterId!!
        val lastMeta = lastRowMetaByChapter[finalId]
        val lastPage = lastMeta?.pageIndex
            ?: visiblePageRows.lastOrNull { it.second.chapterId == finalId }?.second?.pageIndex
            ?: 0
        finalId to lastPage
    } else {
        val firstPage = visiblePageRows.firstOrNull()?.second
        if (firstPage != null) {
            firstPage.chapterId!! to firstPage.pageIndex!!
        } else {
            // Only a boundary/divider is visible (e.g. overscrolled onto StartBoundary or EndBoundary).
            val fallbackChapterId = if (endBoundaryVisible || atStreamBottom) {
                lastLoadedChapterId ?: loadedChapterOrder.first()
            } else {
                loadedChapterOrder.first()
            }
            val fallbackPage = if (endBoundaryVisible || atStreamBottom) {
                lastRowMetaByChapter[fallbackChapterId]?.pageIndex ?: 0
            } else {
                0
            }
            fallbackChapterId to fallbackPage
        }
    }

    val visiblePageRangeEnd = visiblePageRows
        .filter { it.second.chapterId == activeChapterId }
        .maxOfOrNull { it.second.pageIndex!! }
        ?.coerceAtLeast(activePageIndex)
        ?: activePageIndex

    val lastBlockMeta = lastLoadedChapterId?.let { lastRowMetaByChapter[it] }
    val lastVisiblePageInFinalBlock = if (lastLoadedChapterId != null) {
        visiblePageRows.filter { it.second.chapterId == lastLoadedChapterId }.maxOfOrNull { it.second.pageIndex!! }
    } else null
    val pagesRemainingInFinalBlock = if (lastBlockMeta != null && lastVisiblePageInFinalBlock != null) {
        (lastBlockMeta.chapterPageCount - 1) - lastVisiblePageInFinalBlock
    } else Int.MAX_VALUE

    val shouldPreloadNext = hasMoreStreamChapters &&
        !loadingNextChapter &&
        !hasNextChapterError &&
        (lastVisibleIndex >= (rows.lastIndex - 2).coerceAtLeast(0) || pagesRemainingInFinalBlock <= 3)

    return WebtoonViewportProgress(
        activeChapterId = activeChapterId,
        activePageIndex = activePageIndex,
        visiblePageRangeEnd = visiblePageRangeEnd,
        completedChapterIds = completed,
        shouldPreloadNext = shouldPreloadNext,
    )
}
