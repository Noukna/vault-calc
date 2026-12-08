package com.simplecalc.app.store

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Primitives : uniquement des API standard (javax.crypto, Keystore, BouncyCastle Argon2). */
object Crypto {
    private val rnd = SecureRandom()

    fun random(n: Int): ByteArray = ByteArray(n).also { rnd.nextBytes(it) }

    fun wipe(b: ByteArray?) { b?.fill(0) }

    fun argon2(secret: ByteArray, salt: ByteArray, memKb: Int, iters: Int, par: Int): ByteArray {
        val p = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(iters)
            .withMemoryAsKB(memKb)
            .withParallelism(par)
            .withSalt(salt)
            .build()
        val g = Argon2BytesGenerator()
        g.init(p)
        val out = ByteArray(32)
        g.generateBytes(secret, out, 0, out.size)
        return out
    }

    /** AES-256-GCM : sortie = IV(12) || chiffre+tag. */
    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray {
        val iv = random(12)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(aad)
        return iv + c.doFinal(plain)
    }

    fun open(key: ByteArray, blob: ByteArray, aad: ByteArray): ByteArray {
        require(blob.size >= 12 + 16)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, blob.copyOfRange(0, 12)))
        c.updateAAD(aad)
        return c.doFinal(blob, 12, blob.size - 12)
    }

    /** Sous-cle (HKDF-Expand, 1 bloc) a partir de la cle maitresse (deja uniformement aleatoire). */
    fun subKey(master: ByteArray, info: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(master, "HmacSHA256"))
        mac.update(info.toByteArray(Charsets.UTF_8))
        mac.update(1.toByte())
        return mac.doFinal()
    }
}

/** Cle liee a l'appareil, non exportable (Android Keystore, StrongBox si possible). */
object DeviceKey {
    private const val ALIAS = "calc_device_v1"

    private fun generate(strongBox: Boolean): SecretKey {
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val b = KeyGenParameterSpec.Builder(
            ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
        if (strongBox && Build.VERSION.SDK_INT >= 28) b.setIsStrongBoxBacked(true)
        kg.init(b.build())
        return kg.generateKey()
    }

    private fun selfTest(k: SecretKey): Boolean = try {
        val aad = byteArrayOf(1, 2, 3)
        val data = byteArrayOf(9, 8, 7)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, k)
        c.updateAAD(aad)
        val out = c.doFinal(data)
        val d = Cipher.getInstance("AES/GCM/NoPadding")
        d.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, c.iv))
        d.updateAAD(aad)
        d.doFinal(out).contentEquals(data)
    } catch (t: Throwable) {
        false
    }

    @Synchronized
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        try {
            val k = generate(true)
            if (selfTest(k)) return k
        } catch (t: Throwable) {
            // StrongBox indisponible : on retombe sur le TEE
        }
        try { ks.deleteEntry(ALIAS) } catch (t: Throwable) { }
        return generate(false)
    }

    /** Sortie = IV(12) || chiffre+tag. L'IV est genere par le Keystore. */
    fun wrap(plain: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        c.updateAAD(aad)
        val out = c.doFinal(plain)
        return c.iv + out
    }

    fun unwrap(blob: ByteArray, aad: ByteArray): ByteArray {
        require(blob.size >= 12 + 16)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob.copyOfRange(0, 12)))
        c.updateAAD(aad)
        return c.doFinal(blob, 12, blob.size - 12)
    }
}

/** En-tete versionne du coffre : parametres Argon2 + cle maitresse double-enveloppee. */
class Header(
    val memKb: Int, val iters: Int, val par: Int,
    val salt: ByteArray, val wrapped: ByteArray
) {
    fun prefix(): ByteArray =
        ByteBuffer.allocate(33)
            .put(MAGIC).put(VERSION.toByte())
            .putInt(memKb).putInt(iters).putInt(par).put(salt)
            .array()

    fun encode(): ByteArray =
        ByteBuffer.allocate(33 + 4 + wrapped.size)
            .put(prefix()).putInt(wrapped.size).put(wrapped).array()

    companion object {
        private val MAGIC = "SCV1".toByteArray(Charsets.US_ASCII)
        private const val VERSION = 1

        /** Parse en validant toutes les longueurs : renvoie null si corrompu. */
        fun parse(b: ByteArray): Header? {
            return try {
                if (b.size < 37 || b.size > 2048) return null
                val bb = ByteBuffer.wrap(b)
                val magic = ByteArray(4); bb.get(magic)
                if (!magic.contentEquals(MAGIC)) return null
                if (bb.get().toInt() != VERSION) return null
                val mem = bb.getInt(); val iters = bb.getInt(); val par = bb.getInt()
                if (mem !in 8..262144 || iters !in 1..10 || par !in 1..4) return null
                val salt = ByteArray(16); bb.get(salt)
                val n = bb.getInt()
                if (n < 28 || n != bb.remaining()) return null
                val w = ByteArray(n); bb.get(w)
                Header(mem, iters, par, salt, w)
            } catch (e: Exception) {
                null
            }
        }
    }
}

object Keys {
    const val MEM_KB = 65536   // 64 MiB
    const val ITERS = 3
    const val PAR = 1

    /** MK -> AES-GCM(cle issue du code) -> AES-GCM(cle Keystore de l'appareil). */
    fun wrap(mk: ByteArray, code: ByteArray): Header {
        val salt = Crypto.random(16)
        val aad = Header(MEM_KB, ITERS, PAR, salt, ByteArray(0)).prefix()
        val kek = Crypto.argon2(code, salt, MEM_KB, ITERS, PAR)
        try {
            val inner = Crypto.seal(kek, mk, aad)
            val outer = DeviceKey.wrap(inner, aad)
            return Header(MEM_KB, ITERS, PAR, salt, outer)
        } finally {
            Crypto.wipe(kek)
        }
    }

    /** Renvoie la cle maitresse, ou null si le code est faux / donnees alterees. Ne plante jamais. */
    fun unwrap(h: Header, code: ByteArray): ByteArray? {
        return try {
            val aad = Header(h.memKb, h.iters, h.par, h.salt, ByteArray(0)).prefix()
            val kek = Crypto.argon2(code, h.salt, h.memKb, h.iters, h.par)
            try {
                val inner = DeviceKey.unwrap(h.wrapped, aad)
                Crypto.open(kek, inner, aad)
            } finally {
                Crypto.wipe(kek)
            }
        } catch (t: Throwable) {
            null
        }
    }
}
