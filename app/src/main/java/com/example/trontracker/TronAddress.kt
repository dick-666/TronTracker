package com.example.trontracker

import java.math.BigInteger
import java.security.MessageDigest

/** Проверка TRON-адреса в формате Base58Check (T..., 34 символа). */
object TronAddress {
    private const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

    fun isValid(address: String): Boolean {
        if (address.length != 34 || address[0] != 'T') return false
        val decoded = decode(address) ?: return false
        if (decoded.size != 25 || decoded[0] != 0x41.toByte()) return false
        val payload = decoded.copyOfRange(0, 21)
        val checksum = decoded.copyOfRange(21, 25)
        val hash = sha256(sha256(payload))
        return checksum.contentEquals(hash.copyOfRange(0, 4))
    }

    /** 20 байт адреса (без префикса 0x41) в hex — параметр для вызова смарт-контракта. */
    fun toHex20(address: String): String? {
        if (!isValid(address)) return null
        val decoded = decode(address) ?: return null
        return decoded.copyOfRange(1, 21).joinToString("") { "%02x".format(it) }
    }

    private fun decode(s: String): ByteArray? {
        var num = BigInteger.ZERO
        val base = BigInteger.valueOf(58)
        for (c in s) {
            val index = ALPHABET.indexOf(c)
            if (index < 0) return null
            num = num.multiply(base).add(BigInteger.valueOf(index.toLong()))
        }
        var bytes = num.toByteArray()
        if (bytes.size > 1 && bytes[0] == 0.toByte()) {
            bytes = bytes.copyOfRange(1, bytes.size)
        }
        val leadingZeros = s.takeWhile { it == '1' }.length
        return ByteArray(leadingZeros) + bytes
    }

    private fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)
}
