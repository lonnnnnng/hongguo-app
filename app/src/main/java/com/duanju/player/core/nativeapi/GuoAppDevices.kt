// SPDX-License-Identifier: GPL-3.0-only
// Adapted from Xanerix/guoapp 62fb9d4 provider_hongguo_device.go.
package com.duanju.player.core.nativeapi

import com.duanju.player.core.TaskCancellation
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import org.json.JSONObject

internal data class GuoAppIdentity(val deviceId: String, val installId: String,
    val klink: String = "", val token: String = "") {
    fun valid(): Boolean = listOf(deviceId, installId).all { it.matches(Regex("[0-9]{1,32}")) && it.any { c -> c != '0' } }
}

/** long: 身份只在首次使用或明确失效时注册，保存成功后才发布给并发请求。 */
internal class GuoAppDevices(
    load: () -> GuoAppIdentity?,
    private val save: (GuoAppIdentity) -> Unit,
    private val register: (TaskCancellation?) -> GuoAppIdentity,
    private val now: () -> Long = System::currentTimeMillis,
    private val cooldownMs: Long = 10 * 60_000L
) {
    private val lock = ReentrantLock()
    @Volatile private var identity = load()?.takeIf { it.valid() }
    @Volatile private var pausedUntil = 0L
    @Volatile private var pausedError: Throwable? = null

    fun current(): GuoAppIdentity? = identity

    fun ensure(cancellation: TaskCancellation? = null, rejected: GuoAppIdentity? = null): GuoAppIdentity {
        cancellation?.check()
        identity?.takeIf { it != rejected }?.let { return it }
        if (pausedUntil > now()) throw pausedError ?: IOException("设备注册暂不可用")
        while (!lock.tryLock(100, TimeUnit.MILLISECONDS)) cancellation?.check()
        try {
            cancellation?.check()
            identity?.takeIf { it != rejected }?.let { return it }
            if (pausedUntil > now()) throw pausedError ?: IOException("设备注册暂不可用")
            val registered = try {
                register(cancellation)
            } catch (error: Exception) {
                // long: 服务端明确拒绝时冷却十分钟，避免每次请求都重新注册；网络失败不冷却。
                if (rejectedByServer(error)) {
                    pausedError = error
                    pausedUntil = now() + cooldownMs
                }
                throw error
            }
            if (!registered.valid()) throw IOException("设备注册未返回有效身份")
            cancellation?.check()
            save(registered)
            identity = registered
            pausedUntil = 0L
            pausedError = null
            return registered
        } finally { lock.unlock() }
    }

    private fun rejectedByServer(error: Throwable): Boolean {
        val api = error as? NewApiClient.ApiException ?: return false
        return when (api.kind) {
            // long: 4xx 是明确拒绝（封禁/限流），冷却有意义；5xx 属服务端临时故障，必须允许立即重试。
            NewApiClient.ApiException.Kind.HTTP -> api.httpStatus in 400..499
            NewApiClient.ApiException.Kind.BUSINESS, NewApiClient.ApiException.Kind.STRUCTURE -> true
            else -> false
        }
    }

    companion object {
        fun decode(text: String?): GuoAppIdentity? = runCatching {
            val json = JSONObject(text ?: return null)
            if (json.optInt("schema") != 1) return null
            GuoAppIdentity(json.getString("device_id"), json.getString("iid"),
                json.optString("klink"), json.optString("token")).takeIf { it.valid() }
        }.getOrNull()

        fun encode(identity: GuoAppIdentity): String = JSONObject().put("schema", 1)
            .put("device_id", identity.deviceId).put("iid", identity.installId)
            .put("klink", identity.klink).put("token", identity.token).toString()
    }
}
