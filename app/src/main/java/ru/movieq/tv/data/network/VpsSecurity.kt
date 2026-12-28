package ru.movieq.tv.data.network

import java.security.KeyFactory
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString

internal object VpsSecurity {
    private const val PUBLIC_KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE7T1NeaW7LvZ3xP5INgv+baOziMf8sZbuESKZD+7dkrPsuT8tOikZM4xTgO9lMaj/SEhc8AMfP3XMOlh9kMc49A=="
    private val random by lazy { SecureRandom() }

    fun checkList(text: String, revision: Long, signature: String) {
        require(revision >= 0 && signature.length in 80..104)
        val spec = X509EncodedKeySpec(requireNotNull(PUBLIC_KEY.decodeBase64()).toByteArray())
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(spec))
        verifier.update("movieQ-sources-v1\n$revision\n$text".toByteArray())
        require(verifier.verify(requireNotNull(signature.decodeBase64()).toByteArray()))
    }

    fun report(body: ByteArray, key: String, minute: Long = System.currentTimeMillis() / 60000,
               nonce: String = ByteArray(16).also(random::nextBytes).toByteString().hex()): String {
        require(key.length == 64)
        val message = "POST\n/v1/count\n$minute\n$nonce\n".toByteArray() + body
        val mac = message.toByteString().hmacSha256(key.decodeHex()).hex()
        return "v1.$minute.$nonce.$mac"
    }
}
