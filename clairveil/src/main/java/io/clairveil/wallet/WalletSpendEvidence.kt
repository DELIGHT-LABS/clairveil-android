package io.clairveil.wallet

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.query.requireCanonicalBlock
import io.clairveil.query.ClairveilPrivacyReadApi

/** This receiver holds only wallet liveness and public chain evidence, not the proof preparer. */
internal class WalletSpendEvidence(
    private val material: PrivacyMaterial,
    private val api: ClairveilPrivacyReadApi,
    private val root: SpendRootCheck,
    private val helper: HelperChainEvidence?
) {
    suspend fun verifyRoot(current: AuditProofSnapshot) {
        material.requireOpen()
        root.verify(api, current)
    }

    suspend fun verifyCanonical(current: AuditProofSnapshot) {
        material.requireOpen()
        if (helper != null) {
            helper.verify(current.runtime)
        } else {
            api.requireCanonicalBlock(current.runtime.block, "Spend block changed during verification")
        }
        material.requireOpen()
    }
}
