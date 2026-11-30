package com.music.spotui.data.offline

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.GeneralSecurityException

class OfflineCryptoRecoveryTest {
    @Test fun transientKeystoreErrorNeverOverwritesExistingKey() {
        var created = false
        try {
            OfflineCrypto.resolveFileKey(
                wrapped = "existing-wrapped-key",
                unwrap = { throw GeneralSecurityException("transient keystore lock") },
                create = { created = true; ByteArray(32) to "new-wrapped-key" },
            )
            fail("Expected OfflineKeyUnavailableException")
        } catch (expected: OfflineCrypto.OfflineKeyUnavailableException) {
            assertFalse("create() must never overwrite an existing wrapped key", created)
            assertTrue(expected.cause is GeneralSecurityException)
        }
    }

    @Test fun missingMasterKeyNeverOverwritesExistingWrappedKey() {
        var created = false
        try {
            OfflineCrypto.resolveFileKey(
                wrapped = "existing-wrapped-key",
                unwrap = { throw OfflineCrypto.OfflineKeyUnavailableException("master missing") },
                create = { created = true; ByteArray(32) to "new-wrapped-key" },
            )
            fail("Expected OfflineKeyUnavailableException")
        } catch (_: OfflineCrypto.OfflineKeyUnavailableException) {
            assertFalse(created)
        }
    }

    @Test fun freshInstallCreatesNewKey() {
        val expectedBytes = ByteArray(32) { it.toByte() }
        var created = false
        val key = OfflineCrypto.resolveFileKey(
            wrapped = null,
            unwrap = { error("should not unwrap when null") },
            create = { created = true; expectedBytes to "persisted" },
        )
        assertTrue(created)
        assertArrayEquals(expectedBytes, key.encoded)
    }

    @Test fun validWrappedKeyReturnsUnwrappedSecretWithoutCreating() {
        val expectedBytes = ByteArray(32) { (it + 1).toByte() }
        var created = false
        val key = OfflineCrypto.resolveFileKey(
            wrapped = "wrapped",
            unwrap = { expectedBytes },
            create = { created = true; ByteArray(32) to "overwrite" },
        )
        assertFalse(created)
        assertArrayEquals(expectedBytes, key.encoded)
    }
}
