/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.secure.internal

import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.security.SecureRandom

private const val GCM_TAG_BITS = 128

internal object BouncyCastlePairingCrypto : PairingCrypto {
    private val secureRandom = SecureRandom()

    override fun random(size: Int): ByteString = ByteArray(size).also(secureRandom::nextBytes).toByteString()

    override fun x25519KeyPair(): KeyPair {
        val private = X25519PrivateKeyParameters(secureRandom)
        return KeyPair(private.generatePublicKey().encoded.toByteString(), private.encoded.toByteString())
    }

    override fun x25519(privateKey: ByteString, publicKey: ByteString): ByteString? {
        val agreement = X25519Agreement()
        agreement.init(X25519PrivateKeyParameters(privateKey.toByteArray()))
        val secret = ByteArray(agreement.agreementSize)
        return try {
            agreement.calculateAgreement(X25519PublicKeyParameters(publicKey.toByteArray()), secret, 0)
            secret.toByteString()
        } catch (_: IllegalStateException) {
            null
        }
    }

    override fun mlKemKeyPair(): KeyPair {
        val generator = MLKEMKeyPairGenerator()
        generator.init(MLKEMKeyGenerationParameters(secureRandom, MLKEMParameters.ml_kem_768))
        val pair = generator.generateKeyPair()
        return KeyPair(
            (pair.public as MLKEMPublicKeyParameters).encoded.toByteString(),
            (pair.private as MLKEMPrivateKeyParameters).encoded.toByteString(),
        )
    }

    override fun mlKemEncapsulate(publicKey: ByteString): Encapsulation? = try {
        val key = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_768, publicKey.toByteArray())
        val result = MLKEMGenerator(secureRandom).generateEncapsulated(key)
        Encapsulation(result.encapsulation.toByteString(), result.secret.toByteString())
    } catch (_: IllegalArgumentException) {
        null
    }

    override fun mlKemDecapsulate(privateKey: ByteString, ciphertext: ByteString): ByteString {
        val key = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, privateKey.toByteArray())
        return MLKEMExtractor(key).extractSecret(ciphertext.toByteArray()).toByteString()
    }

    override fun aesGcmSeal(key: ByteString, nonce: ByteString, aad: ByteString, plaintext: ByteString): ByteString =
        gcm(encrypt = true, key, nonce, aad, plaintext)

    override fun aesGcmOpen(key: ByteString, nonce: ByteString, aad: ByteString, sealed: ByteString): ByteString? =
        try {
            gcm(encrypt = false, key, nonce, aad, sealed)
        } catch (_: InvalidCipherTextException) {
            null
        }

    private fun gcm(
        encrypt: Boolean,
        key: ByteString,
        nonce: ByteString,
        aad: ByteString,
        input: ByteString,
    ): ByteString {
        val cipher = GCMBlockCipher.newInstance(AESEngine.newInstance())
        val parameters =
            AEADParameters(KeyParameter(key.toByteArray()), GCM_TAG_BITS, nonce.toByteArray(), aad.toByteArray())
        cipher.init(encrypt, parameters)
        val output = ByteArray(cipher.getOutputSize(input.size))
        val written = cipher.processBytes(input.toByteArray(), 0, input.size, output, 0)
        val total = written + cipher.doFinal(output, written)
        return output.toByteString(0, total)
    }
}
