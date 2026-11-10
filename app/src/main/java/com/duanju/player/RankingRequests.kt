package com.duanju.player

import com.duanju.player.core.nativeapi.RankingSelection
import java.util.concurrent.Callable
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** long: 保留已在途请求供切回复用；两个连接并行，排队任务把当前页面置前，避免慢旧榜堵住所有切换。 */
internal class RankingRequests {
    private val order = AtomicLong()
    private val executor = ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, PriorityBlockingQueue())
    private class Job(val choice: RankingSelection, var priority: Long, action: () -> Unit) :
        FutureTask<Unit>(Callable { action() }), Comparable<Job> {
        override fun compareTo(other: Job) = other.priority.compareTo(priority)
    }
    fun submit(choice: RankingSelection, action: () -> Unit): Future<*> {
        executor.purge()
        return Job(choice, order.incrementAndGet(), action).also(executor::execute)
    }
    fun prioritize(choice: RankingSelection) {
        executor.queue.toList().filterIsInstance<Job>().filter { it.choice == choice }.forEach {
            if (executor.queue.remove(it)) { it.priority = order.incrementAndGet(); executor.queue.offer(it) }
        }
    }
    val isIdle get() = executor.activeCount == 0 && executor.queue.isEmpty()
    fun close() { executor.shutdownNow().filterIsInstance<Future<*>>().forEach { it.cancel(true) } }
}
