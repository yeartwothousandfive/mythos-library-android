package com.mythos.library.testing

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.mythos.library.core.crypto.StringCipher
import kotlinx.coroutines.CoroutineScope
import java.io.File
import java.util.UUID

/**
 * In-memory-ish cipher for tests: round-trips through a visible prefix so tests can
 * assert what was persisted, and can simulate keystore key invalidation.
 */
class FakeStringCipher : StringCipher {
    var failDecrypt = false

    override fun encrypt(plaintext: String): String = PREFIX + plaintext

    override fun decrypt(encoded: String): String? {
        if (failDecrypt) return null
        return encoded.removePrefix(PREFIX).takeIf { encoded.startsWith(PREFIX) }
    }

    private companion object {
        const val PREFIX = "enc:"
    }
}

/** A DataStore backed by a fresh file, isolated from other tests (unlike the app delegate). */
fun testDataStore(context: Context, scope: CoroutineScope): DataStore<Preferences> =
    PreferenceDataStoreFactory.create(scope = scope) {
        File(context.filesDir, "test-${UUID.randomUUID()}.preferences_pb")
    }
