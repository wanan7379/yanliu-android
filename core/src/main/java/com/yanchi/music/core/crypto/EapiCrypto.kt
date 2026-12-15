package com.yanchi.music.core.crypto

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * 网易云 eapi 参数加密。
 * 与 musicdl 的 EapiCryptoUtils 逐字节对齐：MD5 digest + AES-128-ECB/PKCS7 + hex。
 * 注意：拼进 digest 的 JSON 必须与 Python json.dumps 的输出完全一致（", " / ": " 分隔），
 * 否则服务端校验不过。所以这里不用 kotlinx.serialization 的紧凑输出，而是按真实格式手写。
 */
object EapiCrypto {
    private val KEY = "e82ckenh8dichen8".toByteArray(Charsets.UTF_8)
    private const val SALT = "-36cd479b6b5-"

    fun encrypt(urlPath: String, payloadJson: String): String {
        val path = urlPath.replace("/eapi/", "/api/")
        val digest = md5Hex("nobody${path}use${payloadJson}md5forencrypt")
        val plain = "$path$SALT$payloadJson$SALT$digest"
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(KEY, "AES"))
        return cipher.doFinal(plain.toByteArray(Charsets.UTF_8)).joinToString("") {
            "%02x".format(it)
        }
    }

    /** 构造一个「ids/level/encodeType/header」结构，输出格式与 Python json.dumps 一致 */
    fun playerPayload(songId: String, level: String, encodeType: String, requestId: Long): String {
        val headerInner =
            """{"os": "pc", "appver": "", "osver": "", "deviceId": "pyncm!", "requestId": "$requestId"}"""
        val headerEscaped = headerInner.replace("\"", "\\\"")
        return """{"ids": [$songId], "level": "$level", "encodeType": "$encodeType", "header": "$headerEscaped"}"""
    }

    private fun md5Hex(text: String): String {
        val md = MessageDigest.getInstance("MD5")
        return md.digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
