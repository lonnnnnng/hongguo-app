package com.duanju.player.core.nativeapi

import org.json.JSONObject

/** long: UA 与设备参数共同描述一个请求身份，必须整体校验和替换，不能混入安装机器的随机字段。 */
internal class NativeApiProfile private constructor(val device: Map<String, String>, val userAgent: String) {
    companion object {
        internal val fields = ("klink_egdi iid device_id ac channel aid app_name version_code version_name " +
            "device_platform os ssmix device_type device_brand language os_api os_version manifest_version_code " +
            "resolution dpi update_version_code pv_player gender need_personal_recommend player_so_load " +
            "is_android_pad_screen host_abi rom_version compliance_status cdid dragon_device_type user_is_login")
            .split(' ').toSet()

        fun parse(bytes: ByteArray): NativeApiProfile {
            try {
                require(bytes.size in 1..65536)
                val root = JSONObject(String(bytes, Charsets.UTF_8))
                require(root.keys().asSequence().toSet() == setOf("schema", "device", "user_agent"))
                require(root.get("schema") == 1)
                val json = root.getJSONObject("device")
                require(json.keys().asSequence().toSet() == fields)
                val device = fields.associateWith { key ->
                    (json.get(key) as? String)?.takeIf { it.isNotBlank() } ?: error("字段无效")
                }
                // long: aid 固定不变；版本号允许按官方版本对照（默认仍随包内配置的 7.4.2.32）。
                require(device["aid"] == "8662")
                require(device.getValue("version_code").all { it.isDigit() } && device.getValue("version_name").isNotBlank())
                val ua = root.get("user_agent") as? String ?: error("UA 无效")
                require(ua.isNotBlank() && '\r' !in ua && '\n' !in ua)
                return NativeApiProfile(device, ua)
            } catch (_: Exception) {
                // long: JSON 异常可能夹带原始身份值，界面和日志只保留固定错误信息。
                throw IllegalStateException("新版 API 内置 profile 无效")
            }
        }
    }
}
