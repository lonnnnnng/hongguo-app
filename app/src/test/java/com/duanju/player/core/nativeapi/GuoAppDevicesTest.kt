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
        var disk: GuoAppDevices.State? = null
        val devices = GuoAppDevices({ disk }, { disk = it }, { count.incrementAndGet(); first })
        val workers = Executors.newFixedThreadPool(6)
        try {
            val results = workers.invokeAll((0 until 12).map { Callable { devices.ensure() } })
            results.forEach { assertEquals(first, it.get(2, TimeUnit.SECONDS)) }
            assertEquals(1, count.get())
            assertEquals(first, disk?.primary)
            assertNull(disk?.helper)
            assertEquals(first, GuoAppDevices({ disk }, { fail("restored identity must not write") }, { error("must not register") }).ensure())
            assertEquals(second, GuoAppDevices({ GuoAppDevices.State(first, null) }, {}, { second }).ensure(rejected = first))
            assertEquals(first, devices.ensure(rejected = second))
        } finally { workers.shutdownNow() }
    }

    @Test fun helperIdentityRegistersIndependentlyAndRotatesWithoutTouchingPrimary() {
        val saved = mutableListOf<GuoAppDevices.State>()
        val devices = GuoAppDevices({ GuoAppDevices.State(first, null) }, { saved += it }, { second })
        assertEquals(first, devices.ensure())
        assertEquals(second, devices.ensure(helper = true))
        assertEquals(first, devices.current())
        assertEquals(second, devices.current(helper = true))
        assertEquals(first, saved.last().primary)
        assertEquals(second, saved.last().helper)
        assertEquals(1, saved.size)
        // long: 轮换辅助设备只替换辅助槽，主身份保持不变；轮换会重新注册并再保存一次。
        assertEquals(second, devices.ensure(helper = true, rejected = second))
        assertEquals(first, devices.current())
        assertEquals(2, saved.size)
        assertEquals(first, saved.last().primary)
        assertEquals(second, saved.last().helper)
        val rotated = GuoAppDevices({ GuoAppDevices.State(first, second) }, { saved += it }, { first })
        assertEquals(first, rotated.ensure(helper = true, rejected = second))
        assertEquals(first, saved.last().helper)
        assertEquals(first, saved.last().primary)
    }

    @Test fun invalidRegistrationOrPersistenceFailureNeverPublishesIdentity() {
        val invalid = GuoAppDevices({ null }, { fail("invalid identity must not persist") }, { GuoAppIdentity("0", "0") })
        assertThrows(IOException::class.java) { invalid.ensure() }
        assertNull(invalid.current())
        assertNull(invalid.current(helper = true))
        val unwritable = GuoAppDevices({ null }, { throw IOException("disk full") }, { first })
        assertThrows(IOException::class.java) { unwritable.ensure() }
        assertNull(unwritable.current())
        val canceled = TaskCancellation().apply { cancel() }
        assertThrows(java.util.concurrent.CancellationException::class.java) { unwritable.ensure(canceled) }
        assertNull(unwritable.current())
    }

    @Test fun storedStateIsValidatedOnBothSlotsAndLegacySchemaMigratesToPrimary() {
        val round = GuoAppDevices.decode(GuoAppDevices.encode(GuoAppDevices.State(first, second)))
        assertEquals(first, round?.primary)
        assertEquals(second, round?.helper)
        assertEquals(first, GuoAppDevices.decode(GuoAppDevices.encode(GuoAppDevices.State(first, null)))?.primary)
        assertNull(GuoAppDevices.decode(GuoAppDevices.encode(GuoAppDevices.State(first, null)))?.helper)
        // long: 旧 schema=1 是单身份格式，必须无损迁移为主身份（含 klink/token）。
        val legacy = GuoAppIdentity(first.deviceId, first.installId, "k", "t")
        assertEquals(legacy, GuoAppDevices.decode(
            """{"schema":1,"device_id":"1234567890123456","iid":"2345678901234567","klink":"k","token":"t"}""")?.primary)
        assertNull(GuoAppDevices.decode(
            """{"schema":1,"device_id":"1234567890123456","iid":"2345678901234567","klink":"k","token":"t"}""")?.helper)
        for (value in listOf(null, "bad", "{}",
            """{"schema":3,"device_id":"1234567890123456","iid":"2345678901234567"}""")) assertNull(GuoAppDevices.decode(value))
        // long: 非法身份不得从持久化数据复活，两槽都为空等价于无状态。
        val invalid = GuoAppDevices.decode("""{"schema":2,"primary":{"device_id":"0","iid":"1234567890123456"}}""")
        assertNull(invalid?.primary)
        assertNull(invalid?.helper)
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
