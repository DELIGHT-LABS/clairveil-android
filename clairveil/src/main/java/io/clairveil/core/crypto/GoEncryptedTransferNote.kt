package io.clairveil.core.crypto

internal data class GoEncryptedTransferNote(
    val ciphertext: ByteArray,
    val viewTag: ByteArray
)
