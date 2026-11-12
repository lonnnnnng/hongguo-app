// SPDX-License-Identifier: GPL-3.0-only
// Adapted from Xanerix/guoapp 62fb9d4 provider_hongguo_device.go.
package com.duanju.player.core.nativeapi

import com.duanju.player.core.TaskCancellation
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import org.json.JSONObject

internal data class GuoAppIdentity(val deviceId: String, val installId: String) {
    fun valid(): Boolean = listOf(deviceId, installId).all { it.matches(Regex("[0-9]{1,32}")) && it.any { c -> c != '0' } }
}

/** long: 身份只在首次使用或明确失效时注册，保存成功后才发布给并发请求。 */
internal class GuoAppDevices(
    load: () -> GuoAppIdentity?,
    private val save: (GuoAppIdentity) -> Unit,
    private val register: (TaskCancellation?) -> GuoAppIdentity
) {
    private val lock = ReentrantLock()
    @Volatile private var identity = load()?.takeIf { it.valid() }

    fun current(): GuoAppIdentity? = identity

    fun ensure(cancellation: TaskCancellation? = null, rejected: GuoAppIdentity? = null): GuoAppIdentity {
        cancellation?.check()
        identity?.takeIf { it != rejected }?.let { return it }
        while (!lock.tryLock(100, TimeUnit.MILLISECONDS)) cancellation?.check()
        try {
            cancellation?.check()
            identity?.takeIf { it != rejected }?.let { return it }
            val registered = register(cancellation)
            if (!registered.valid()) throw IOException("设备注册未返回有效身份")
            cancellation?.check()
            save(registered)
            identity = registered
            return registered
        } finally { lock.unlock() }
    }

    companion object {
        fun decode(text: String?): GuoAppIdentity? = runCatching {
            val json = JSONObject(text ?: return null)
            if (json.optInt("schema") != 1) return null
            GuoAppIdentity(json.getString("device_id"), json.getString("iid")).takeIf { it.valid() }
        }.getOrNull()

        fun encode(identity: GuoAppIdentity): String = JSONObject().put("schema", 1)
            .put("device_id", identity.deviceId).put("iid", identity.installId).toString()
    }
}
