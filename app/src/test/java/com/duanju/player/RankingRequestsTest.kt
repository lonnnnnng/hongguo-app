package com.duanju.player

import com.duanju.player.core.TaskCancellation
import com.duanju.player.core.nativeapi.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList

class RankingRequestsTest {
    private fun choice(id: Int) = RankingSelection("c$id", "b$id")

    @Test fun twoWorkersStayBoundedAndCurrentQueuedSelectionRunsFirst() {
        val requests = RankingRequests()
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val ran = CopyOnWriteArrayList<Int>()
        try {
            val blockers = (0..1).map { requests.submit(choice(it)) { started.countDown(); release.await() } }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val older = requests.submit(choice(2)) { ran += 2 }
            val newer = requests.submit(choice(3)) { ran += 3 }
            requests.prioritize(choice(2))
            assertTrue(ran.isEmpty())
            // long: 只释放一个工作线程，确保观察的是排队顺序而非两个线程执行日志的竞争。
            blockers.first().cancel(true)
            older.get(2, TimeUnit.SECONDS); newer.get(2, TimeUnit.SECONDS)
            assertEquals(listOf(2, 3), ran)
        } finally { release.countDown(); requests.close() }
    }

    @Test fun lruUsesVisitsAndProtectsCurrentAndInFlightPages() {
        val state = RankingState()
        state.selection = choice(0)
        for (i in 0..24) {
            state.visit(choice(i))
            state.pages[choice(i)] = RankingState.PageState(emptyList(), null, "")
        }
        state.inFlight[choice(1)] = TaskCancellation()
        state.visit(choice(2))
        state.trimPages()
        assertEquals(24, state.pages.size)
        assertFalse(choice(3) in state.pages)
        assertTrue(listOf(0, 1, 2).all { choice(it) in state.pages })
    }

    @Test fun failureEvictionKeepsCachedPageVisitAndDropsOrphanedSelections() {
        val state = RankingState()
        state.selection = choice(99)
        state.pages[choice(0)] = RankingState.PageState(emptyList(), null, "")
        for (i in 0..24) { state.visit(choice(i)); state.failures[choice(i)] = true }
        val visit = state.visits[choice(0)]
        state.visit(choice(50))
        state.trimPages()
        assertFalse(choice(0) in state.failures)
        assertEquals(visit, state.visits[choice(0)])
        assertFalse(choice(50) in state.visits)
    }

    @Test fun inactiveItemBudgetEvictsOldestPageButDoesNotDiscardCurrentList() {
        val state = RankingState()
        fun rows(count: Int) = (1..count).map { RankingEntry("$it", "剧$it", null, it, "", "", "") }
        state.selection = choice(0)
        for ((id, size) in listOf(0 to 5000, 1 to 2500, 2 to 2000)) {
            state.visit(choice(id)); state.pages[choice(id)] = RankingState.PageState(rows(size), null, "")
        }
        state.trimPages()
        assertEquals(setOf(choice(0), choice(2)), state.pages.keys)
    }
}
