package io.clairveil.sample.wallet

import io.clairveil.core.account.PrivacyMaterial

internal class DevelopmentAccount(val id: String, val label: String, val address: String, val signer: DevelopmentSigner, val material: PrivacyMaterial) : AutoCloseable {
    override fun close() { material.close(); signer.close() }
    override fun toString(): String = label
}
