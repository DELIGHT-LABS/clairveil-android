package io.clairveil.evm.abi

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.encoding.Hex
import org.bouncycastle.jcajce.provider.digest.Keccak

private const val OUTPUT = "(bytes,bytes,bytes,uint32,uint32,bytes,bytes,bytes,bytes,bytes)"
private const val AUDIT = "(bytes,uint64,bytes)"
private const val TRANSFER = "(bytes,bytes,bytes[],$OUTPUT[],uint64,$AUDIT)"

internal enum class IPrivacyMethod(val kind: AuditKind, signature: String, event: String, val topics: Int) {
    DEPOSIT(AuditKind.DEPOSIT, "deposit(($OUTPUT,bytes,uint64,$AUDIT))", "PrivacyDeposit(address,address,string,bytes)", 3),
    WITHDRAW(AuditKind.WITHDRAW, "withdraw((bytes,bytes,bytes,string,address,uint64,$AUDIT))", "PrivacyWithdraw(address,address,address,string)", 4),
    TRANSFER_NOTES(AuditKind.TRANSFER, "transfer($TRANSFER)", "PrivacyTransfer(address,address,bytes)", 3),
    BATCH(AuditKind.BATCH_TRANSFER, "singleProofBatchTransfer($TRANSFER)", "PrivacySingleProofBatchTransfer(address,address,bytes32,bytes,uint8,uint8)", 4);

    val eventTopic = "0x" + Hex.encode(Keccak.Digest256().digest(event.encodeToByteArray()))
    val selector = Hex.encode(Keccak.Digest256().digest(signature.encodeToByteArray()).copyOf(4))
}
