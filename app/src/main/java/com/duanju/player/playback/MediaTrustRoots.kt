package com.duanju.player.playback

import android.content.Context
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** long: native TLS 使用当前 App 的默认信任根，不能依赖开发机证书或关闭主机名验证。 */
object MediaTrustRoots {
    @Synchronized fun snapshot(context: Context): File {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        val roots = factory.trustManagers.filterIsInstance<X509TrustManager>()
            .flatMap { it.acceptedIssuers.toList() }
            .map { Base64.getEncoder().encodeToString(it.encoded) }.distinct().sorted()
        if (roots.isEmpty()) throw IOException("系统 TLS 信任库为空")
        val pem = roots.joinToString("") { cert ->
            "-----BEGIN CERTIFICATE-----\n" + cert.chunked(64).joinToString("\n") + "\n-----END CERTIFICATE-----\n"
        }.toByteArray(Charsets.US_ASCII)
        val hash = MessageDigest.getInstance("SHA-256").digest(pem).joinToString("") { "%02x".format(it) }
        val dir = File(context.noBackupFilesDir, "native-media-trust")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("TLS 信任目录无法创建")
        val target = File(dir, "$hash.pem")
        if (target.isFile && target.readBytes().contentEquals(pem)) return target
        // long: 旧播放会话继续持有旧快照路径，系统根变化时生成新文件，不在读取中覆盖。
        val tmp = File.createTempFile("roots-", ".tmp", dir)
        try {
            tmp.outputStream().use { it.write(pem); it.fd.sync() }
            if (!tmp.renameTo(target)) throw IOException("TLS 信任文件发布失败")
        } finally { tmp.delete() }
        return target
    }
}
