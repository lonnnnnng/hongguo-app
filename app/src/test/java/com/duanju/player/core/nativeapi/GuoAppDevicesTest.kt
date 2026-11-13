package com.duanju.player.core.nativeapi

import com.duanju.player.core.TaskCancellation
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class GuoAppDevicesTest {
    private val first = GuoAppIdentity("1234567890123456", "2345678901234567")
    private val second = GuoAppIdentity("3456789012345678", "4567890123456789")

    @Test fun concurrentFirstRequestsShareOneRegistrationAndPersistBeforeUse() {
        val count = AtomicInteger()
        var disk: GuoAppIdentity? = null
        val devices = GuoAppDevices({ disk }, { disk = it }, { count.incrementAndGet(); first })
        val workers = Executors.newFixedThreadPool(6)
        try {
            val results = workers.invokeAll((0 until 12).map { Callable { devices.ensure() } })
            results.forEach { assertEquals(first, it.get(2, TimeUnit.SECONDS)) }
            assertEquals(1, count.get())
            assertEquals(first, disk)
            assertEquals(first, GuoAppDevices({ disk }, { fail("restored identity must not write") }, { error("must not register") }).ensure())
            assertEquals(second, GuoAppDevices({ first }, {}, { second }).ensure(rejected = first))
            assertEquals(first, devices.ensure(rejected = second))
        } finally { workers.shutdownNow() }
    }

    @Test fun invalidRegistrationOrPersistenceFailureNeverPublishesIdentity() {
        val invalid = GuoAppDevices({ null }, { fail("invalid identity must not persist") }, { GuoAppIdentity("0", "0") })
        assertThrows(IOException::class.java) { invalid.ensure() }
        assertNull(invalid.current())
        val unwritable = GuoAppDevices({ null }, { throw IOException("disk full") }, { first })
        assertThrows(IOException::class.java) { unwritable.ensure() }
        assertNull(unwritable.current())
        val canceled = TaskCancellation().apply { cancel() }
        assertThrows(java.util.concurrent.CancellationException::class.java) { unwritable.ensure(canceled) }
        assertNull(unwritable.current())
    }

    @Test fun storedIdentityIsValidatedAndNoSensitiveValueAppearsInErrors() {
        assertEquals(first, GuoAppDevices.decode(GuoAppDevices.encode(first)))
        for (value in listOf(null, "bad", "{}", """{"schema":1,"device_id":"0","iid":"123"}""",
            """{"schema":2,"device_id":"123","iid":"234"}""")) assertNull(GuoAppDevices.decode(value))
    }

    @Test fun serverRejectionPausesFurtherRegistrationsDuringCooldown() {
        var now = 0L
        val calls = AtomicInteger()
        val devices = GuoAppDevices(
            { null }, {}, {
                calls.incrementAndGet()
                throw NewApiClient.ApiException("拒绝", NewApiClient.ApiException.Kind.HTTP, httpStatus = 403)
            }, now = { now }, cooldownMs = 600_000L
        )
        assertThrows(NewApiClient.ApiException::class.java) { devices.ensure() }
        assertEquals(1, calls.get())
        // 冷却期内不再触发注册，直接返回同样的失败。
        assertThrows(NewApiClient.ApiException::class.java) { devices.ensure() }
        assertEquals(1, calls.get())
        now = 600_001L
        assertThrows(NewApiClient.ApiException::class.java) { devices.ensure() }
        assertEquals(2, calls.get())
    }

    @Test fun serverErrorDoesNotPauseRegistration() {
        var calls = 0
        val devices = GuoAppDevices(
            { null }, {}, {
                if (++calls == 1) throw NewApiClient.ApiException("临时故障", NewApiClient.ApiException.Kind.HTTP, httpStatus = 503)
                first
            }, now = { 0L }, cooldownMs = 600_000L
        )
        assertThrows(NewApiClient.ApiException::class.java) { devices.ensure() }
        // 5xx 是服务端临时故障，不得冷却，下一次请求必须立即重试注册。
        assertEquals(first, devices.ensure())
        assertEquals(2, calls)
    }

    @Test fun networkFailureDoesNotPauseAndCanRetryImmediately() {
        val calls = AtomicInteger()
        val devices = GuoAppDevices(
            { null }, {}, {
                if (calls.incrementAndGet() == 1) throw IOException("network")
                first
            }, now = { 0L }, cooldownMs = 600_000L
        )
        assertThrows(IOException::class.java) { devices.ensure() }
        assertEquals(first, devices.ensure())
        assertEquals(2, calls.get())
    }
}