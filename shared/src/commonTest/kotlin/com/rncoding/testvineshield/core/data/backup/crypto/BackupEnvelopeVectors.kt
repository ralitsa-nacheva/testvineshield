package com.rncoding.testvineshield.core.data.backup.crypto

import com.rncoding.testvineshield.core.domain.backup.*
import kotlin.test.*

/** Public independent deterministic fixtures, not real passwords/records or production entropy. */
internal object BackupEnvelopeVectors {
    data class Vector(val passwordHex: String, val plaintextHex: String, val saltHex: String, val ivHex: String, val envelopeHex: String)
    val values = listOf(
        Vector("76696e6579617264206261636b75702070617373706872617365", "", "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f", "6465666768696a6b6c6d6e6f70717273", "5653484c44424b3101000927c0000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f000000106465666768696a6b6c6d6e6f7071727396cc17a76dfe1147a9fb334e76b5da9cd537393a92719191950b8eb31416d07702d46b419f0233c0a3a33b09f85f82fa"),
        Vector("d09bd0bed0b7d0b5f09f8cbf20636166c3a9006261636b75702070617373706872617365", "7b226e6f746573223a22d09bd0bed0b7d0b520f09f8cbf222c227175616e74697479223a312e32352c22756e6974223a6e756c6c7d", "25262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f4041424344", "999a9b9c9d9e9fa0a1a2a3a4a5a6a7a8", "5653484c44424b3101000927c025262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f404142434400000040999a9b9c9d9e9fa0a1a2a3a4a5a6a7a8f3edb76d39273c474c11ea037a468781ca2c1aceadbeb45f82dc42161bb01a5e05fe626ae94f15e5ab808d4698cc5cddf8f9c1eb4a651a1edcd3465e5de1c5a42e5995cce5c1d6c8ff4e5d3056bf5390272efd21042baa516cbc777a487635a9"),
        Vector("6c6f6e672070617373706872617365207878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878", "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f202122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f404142434445464748494a4b4c4d4e4f505152535455565758595a5b5c5d5e5f606162636465666768696a6b6c6d6e6f707172737475767778797a7b7c7d7e7f808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9fa0a1a2a3a4a5a6a7a8a9aaabacadaeafb0b1b2b3b4b5b6b7b8b9babbbcbdbebfc0c1c2c3c4c5c6c7c8c9cacbcccdcecfd0d1d2d3d4d5d6d7d8d9dadbdcdddedfe0e1e2e3e4e5e6e7e8e9eaebecedeeeff0f1f2f3f4f5f6f7f8f9fafbfcfdfeff", "4a4b4c4d4e4f505152535455565758595a5b5c5d5e5f60616263646566676869", "cecfd0d1d2d3d4d5d6d7d8d9dadbdcdd", "5653484c44424b3101000927c04a4b4c4d4e4f505152535455565758595a5b5c5d5e5f6061626364656667686900000110cecfd0d1d2d3d4d5d6d7d8d9dadbdcddbe5522d16f3dca37ecaa8a9767184b0bfde47986dfc7801f9df3b89b442bc586908913c939c7caba911937ca56aaf565cc7d934283e5906a1b08bf76af4b3518e89698e1dfc7af081785574102fc00d03b18d51f4b315df51407020395babe71e1d5f826781dd0ea9ec5ed7f6447a6939b3d740ce54953c12065c5569ff17162b83894af63d202dca03085ef36e3898f2dd7696f883f6d30bd16bfd688992697ecfbbfee7e457bf0d8a5b578f9b9de137eef728c885b4fb56482794ef7e75ecf1389fc64eee04cd61d41e3b76fb63038f1acab4f673eebd8467c03d943db5acff03bd389c73b3d143c49b0174b57b22499b83a47ba940611dd449d5c7c341b7b6fa56321b10fc67f39d8774282bdcc549ba4cea31dcc4d449f20bf3a9e16a7631aeb6a47abbad6d5a6618b56dbaedbc9"),
    )
    fun hex(value: String): ByteArray = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    suspend fun assertVectors(provider: BackupCryptoProvider) {
        for (vector in values) {
            var calls = 0
            val deterministic = object : BackupCryptoProvider by provider {
                override fun randomBytes(count: Int): ByteArray {
                    val result = hex(if (calls++ == 0) vector.saltHex else vector.ivHex)
                    assertEquals(count, result.size)
                    return result
                }
            }
            val cipher = BackupEnvelopeCipher(deterministic)
            val password = hex(vector.passwordHex).decodeToString().toCharArray()
            try {
                assertContentEquals(hex(vector.envelopeHex), cipher.seal(hex(vector.plaintextHex), password))
                assertContentEquals(hex(vector.plaintextHex), cipher.open(hex(vector.envelopeHex), password))
                assertEquals(2, calls)
            } finally { password.fill('\u0000') }
        }
    }
}
