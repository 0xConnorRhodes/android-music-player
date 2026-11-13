package com.connor.music_player.push

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Ed25519 signature verification (RFC 8032), verify-only, no native or
 * provider dependency: Android's platform Ed25519 availability varies by
 * API level and provider, and this check gates arbitrary intent launches,
 * so it must behave identically everywhere. Points are extended twisted
 * Edwards coordinates for a = -1; all arithmetic is BigInteger mod q.
 * Inputs are one short message per command, so affine-free extended
 * formulas are fast enough.
 *
 * Pinned by the RFC 8032 test vectors and by shared vectors with the
 * backend signer (apps/api-example-com/tests/signed_push_vectors.json)
 * in Ed25519Test.
 */
object Ed25519 {
    private val Q: BigInteger =
        BigInteger.TWO.pow(255).subtract(BigInteger.valueOf(19))
    private val L: BigInteger = BigInteger.TWO.pow(252).add(
        BigInteger("27742317777372353535851937790883648493")
    )
    private val D: BigInteger = mod(
        BigInteger.valueOf(-121665).multiply(modInv(BigInteger.valueOf(121666)))
    )
    private val I: BigInteger = BigInteger.TWO.modPow(Q.subtract(BigInteger.ONE).divide(BigInteger.valueOf(4)), Q)
    private val BY: BigInteger = mod(
        BigInteger.valueOf(4).multiply(modInv(BigInteger.valueOf(5)))
    )
    private val BX: BigInteger = recoverX(BY, 0)

    private fun mod(v: BigInteger): BigInteger = v.mod(Q)
    private fun modInv(v: BigInteger): BigInteger = mod(v).modInverse(Q)
    private fun add(a: BigInteger, b: BigInteger) = mod(a.add(b))
    private fun sub(a: BigInteger, b: BigInteger) = mod(a.subtract(b))
    private fun mul(a: BigInteger, b: BigInteger) = mod(a.multiply(b))

    /** Extended point (X, Y, Z, T) with x = X/Z, y = Y/Z, T = XY/Z. */
    private data class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    private val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
    private val BASE = Point(BX, BY, BigInteger.ONE, mul(BX, BY))

    private fun pointAdd(p: Point, r: Point): Point {
        val a = mul(sub(p.y, p.x), sub(r.y, r.x))
        val b = mul(add(p.y, p.x), add(r.y, r.x))
        val c = mul(mul(BigInteger.TWO, D), mul(p.t, r.t))
        val d2 = mul(BigInteger.TWO, mul(p.z, r.z))
        val e = sub(b, a)
        val f = sub(d2, c)
        val g = add(d2, c)
        val h = add(b, a)
        return Point(mul(e, f), mul(g, h), mul(f, g), mul(e, h))
    }

    private fun pointDouble(p: Point): Point {
        val a = mul(p.x, p.x)
        val b = mul(p.y, p.y)
        val c = mul(BigInteger.TWO, mul(p.z, p.z))
        val dNeg = mod(a.negate())
        val e = sub(sub(mul(add(p.x, p.y), add(p.x, p.y)), a), b)
        val g = add(dNeg, b)
        val f = sub(g, c)
        val h = sub(dNeg, b)
        return Point(mul(e, f), mul(g, h), mul(f, g), mul(e, h))
    }

    private fun scalarMult(p: Point, e: BigInteger): Point {
        var result = IDENTITY
        var addend = p
        var bits = e
        while (bits > BigInteger.ZERO) {
            if (bits.testBit(0)) result = pointAdd(result, addend)
            addend = pointDouble(addend)
            bits = bits.shiftRight(1)
        }
        return result
    }

    private fun pointsEqual(p: Point, r: Point): Boolean =
        mul(p.x, r.z) == mul(r.x, p.z) && mul(p.y, r.z) == mul(r.y, p.z)

    private fun recoverX(y: BigInteger, sign: Int): BigInteger {
        // x = sqrt((y^2 - 1) / (d y^2 + 1)); xx is that quotient.
        val yy = mul(y, y)
        val xx = mul(sub(yy, BigInteger.ONE), modInv(add(mul(D, yy), BigInteger.ONE)))
        var x = xx.modPow(Q.add(BigInteger.valueOf(3)).divide(BigInteger.valueOf(8)), Q)
        if (mod(mul(x, x).subtract(xx)) != BigInteger.ZERO) {
            x = mul(x, I)
        }
        require(mod(mul(x, x).subtract(xx)) == BigInteger.ZERO) { "point is not on the curve" }
        if ((x.testBit(0) != (sign == 1))) x = mod(x.negate())
        return x
    }

    private fun decodeInt(bytes: ByteArray, offset: Int, length: Int): BigInteger {
        var v = BigInteger.ZERO
        for (i in length - 1 downTo 0) {
            v = v.shiftLeft(8).add(BigInteger.valueOf((bytes[offset + i].toInt() and 0xff).toLong()))
        }
        return v
    }

    private fun decodePoint(bytes: ByteArray, offset: Int): Point {
        val raw = decodeInt(bytes, offset, 32)
        val sign = if (raw.testBit(255)) 1 else 0
        val y = raw.clearBit(255)
        require(y < Q) { "y out of range" }
        val x = recoverX(y, sign)
        return Point(x, y, BigInteger.ONE, mul(x, y))
    }

    private fun sha512(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-512")
        for (part in parts) md.update(part)
        return md.digest()
    }

    /**
     * Verify [signature] (64 bytes) over [message] for the 32-byte
     * [publicKey]. Returns false for anything malformed; never throws.
     */
    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        return try {
            val a = decodePoint(publicKey, 0)
            val r = decodePoint(signature, 0)
            val s = decodeInt(signature, 32, 32)
            if (s >= L) return false
            val hBytes = sha512(signature.copyOfRange(0, 32), publicKey, message)
            val h = decodeInt(hBytes, 0, 64).mod(L)
            val left = scalarMult(BASE, s)
            val right = pointAdd(r, scalarMult(a, h))
            pointsEqual(left, right)
        } catch (e: Exception) {
            false
        }
    }
}
