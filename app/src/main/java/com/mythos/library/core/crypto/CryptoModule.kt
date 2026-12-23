package com.mythos.library.core.crypto

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Binds the AndroidKeyStore-backed cipher as the production [StringCipher]. */
@Module
@InstallIn(SingletonComponent::class)
abstract class CryptoModule {

    @Binds
    @Singleton
    abstract fun bindStringCipher(impl: KeystoreCrypto): StringCipher
}
