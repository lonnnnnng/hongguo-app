// SPDX-License-Identifier: GPL-3.0-only
// Adapted from Xanerix/guoapp 62fb9d4; see THIRD_PARTY_NOTICES.md.
package com.duanju.player.core.nativeapi

import java.net.URLEncoder
import java.util.UUID
import org.json.JSONObject

/** long: 版本、UA、环境和注册参数作为同一方案维护，身份由注册接口返回。 */
internal object GuoAppProfile {
    const val HOST = "https://api5-normal-sinfonlineb.fqnovel.com"
    const val REGISTER_URL = "https://log.snssdk.com/service/2/device_register/"
    const val USER_AGENT = "com.phoenix.read/73532 (Linux; U; Android 16; zh_CN; 25053RT47C; Build/BP2A.250605.031.A3; Cronet/TTNetVersion:04657795 2026-01-23 QuicVersion:c67e9834 2025-09-08)"
    const val LICENSE = "1611921764"
    val device = mapOf(
        "aid" to "8662", "app_name" to "novelread", "version_code" to "73532", "version_name" to "7.3.5.32",
        "manifest_version_code" to "73532", "update_version_code" to "73532", "channel" to "update_64",
        "device_platform" to "android", "os" to "android", "ssmix" to "a", "device_type" to "25053RT47C",
        "device_brand" to "Redmi", "language" to "zh", "os_api" to "36", "os_version" to "16",
        "resolution" to "1280*2772", "dpi" to "520", "ac" to "wifi"
    )

    fun query(identity: GuoAppIdentity): Map<String, String> = device +
        mapOf("device_id" to identity.deviceId, "iid" to identity.installId)

    // long: 与 Go url.Values.Encode 对齐：键排序、空格为 +、~ 保留，签名后不再重编码。
    fun encode(values: Map<String, String>): String = values.toSortedMap().entries.joinToString("&") {
        "${escape(it.key)}=${escape(it.value)}"
    }

    private fun escape(value: String) = URLEncoder.encode(value, "UTF-8").replace("*", "%2A").replace("%7E", "~")

    fun registration(now: Long): ByteArray {
        val header = JSONObject()
        mapOf<String, Any>(
            "display_name" to "红果免费短剧", "aid" to 8662, "app_version" to "7.3.5.32", "version_code" to 73532,
            "manifest_version_code" to 73532, "update_version_code" to 73532, "channel" to "update_64", "package" to "com.phoenix.read",
            "app_language" to "zh", "os" to "Android", "os_version" to "16", "os_api" to 36, "device_model" to "25053RT47C",
            "device_brand" to "Redmi", "device_manufacturer" to "Xiaomi", "cpu_abi" to "arm64-v8a", "density_dpi" to 520,
            "display_density" to "xxhdpi", "resolution" to "2772x1280", "language" to "zh", "timezone" to 8, "access" to "wifi",
            "openudid" to UUID.randomUUID().toString().replace("-", "").take(16), "clientudid" to UUID.randomUUID().toString(),
            "cdid" to UUID.randomUUID().toString(), "region" to "CN", "tz_name" to "Asia/Shanghai", "tz_offset" to 28800,
            "sim_region" to "cn", "device_platform" to "android", "not_request_sender" to 0, "is_system_app" to 0,
            "sdk_flavor" to "china", "rom" to "OS2.0", "rom_version" to "BP2A.250605.031.A3"
        ).forEach { (key, value) -> header.put(key, value) }
        return JSONObject().put("magic_tag", "ss_app_log").put("header", header).put("_gen_time", now)
            .toString().toByteArray(Charsets.UTF_8)
    }
}
