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
}
