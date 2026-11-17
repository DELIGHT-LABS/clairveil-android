package io.clairveil.prover.v2

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditFieldCipher
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.audit.v2.AuditPlaintext
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.merkle.MerklePath
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.proof.v2.AuditProofIntent
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.transaction.v2.V2OutputBuilder
import io.clairveil.core.transaction.v2.V2OutputPreparation
import io.clairveil.core.types.Bytes32
import io.clairveil.support.V2ProofFixture
import io.clairveil.support.exportAuditPreparationFixture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger

class JvmAuditWitnessBuilderTest {
    private val core = ClairveilCore()
    private val zero = Bytes32.from(ByteArray(32))
    private suspend fun normal(f: V2ProofFixture, kind: AuditKind): NormalCase {
        val owner = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(32) { 3 }))
        val total = BigInteger.ONE.shiftLeft(64)
        fun note(value: BigInteger) = core.createNote(AssetId("uclair"), BaseUnits(value), owner.shieldedAddress)
        val a = note(total); val b = note(BigInteger.ZERO)
        val commitments = listOf(core.noteCommitment(a), core.noteCommitment(b))
        fun path(index: Int): MerklePath {
            val siblings = listOf(commitments[1 - index]) + List(31) { zero }
            var current = BigInteger(1, commitments[index].toByteArray())
            siblings.forEachIndexed { i, sibling ->
                current = GoClairveilCompat.mimcHash(
                    GoClairveilCompat.domainFieldV1("clairveil.note-tree-node.v1"),
                    BigInteger.valueOf(i.toLong()),
                    if (i == 0 && index == 1) BigInteger(1, sibling.toByteArray()) else current,
                    if (i == 0 && index == 1) current else BigInteger(1, sibling.toByteArray())
                )
            }
            return MerklePath(Bytes32.from(V2Encoding.field(current)), siblings, index.toLong())
        }
        val ins = when (kind) { AuditKind.DEPOSIT -> emptyList(); AuditKind.WITHDRAW -> listOf(a); else -> listOf(a, b) }
        val inputs = ins.mapIndexed { i, n -> SpendableNote(n, core.noteCommitment(n), path(i), V2Encoding.noteNullifier(n)) }
        val outputs = when (kind) { AuditKind.DEPOSIT -> listOf(note(total)); AuditKind.WITHDRAW -> emptyList(); else -> listOf(note(total - BigInteger.ONE), note(BigInteger.ONE)) }
        val effects = outputs.mapIndexed { i, n -> V2OutputBuilder().prepare(kind, n, owner, i, includeSelfView = false) }
        val transparent = kind == AuditKind.DEPOSIT || kind == AuditKind.WITHDRAW
        val intent = AuditProofIntent(
            kind,
            2000000000,
            inputs.firstOrNull()?.merklePath?.root,
            inputs.map { it.nullifier!! },
            effects.map { it.effect },
            if (transparent) Amount128.fromBaseUnits(BaseUnits(total)) else null,
            if (transparent) Bytes32.from(V2Encoding.field(a.assetField)) else null,
            if (transparent) ByteArray(20) { 0x31 } else ByteArray(0)
        )
        val preparation = AuditPlaintext.fromNotes(kind, ins, outputs).use { AuditProofPreparation.prepare(f.snapshot(), intent, it, AuditFieldCipher.developmentJvm()) }
        return NormalCase(preparation, inputs, outputs, effects, owner)
    }
    private data class NormalCase(val preparation: AuditProofPreparation, val inputs: List<SpendableNote>, val outputs: List<ClairveilNote>, val effects: List<V2OutputPreparation>, val owner: PrivacyMaterial) : AutoCloseable {
        override fun close() { preparation.close(); effects.forEach { it.close() }; owner.close() }
    }

    @Test
    fun normalNotesAndPathsPackIntoTheOfficialGoSecretSchemaForAllFourCircuits(): Unit = runBlocking {
        val f = V2ProofFixture()
        for (kind in AuditKind.entries) normal(f, kind).use { c ->
            var signatures = 0
            val signer = AuditOwnerSigner { intent ->
                signatures++; assertEquals(c.preparation.ownerIntent(), intent)
                c.owner.spendKey.useBytes { GoClairveilCompat.signNoteHash(BigInteger(1, intent.toByteArray()), BigInteger(1, it)) }
            }
            JvmAuditWitnessBuilder().build(c.preparation, c.inputs, c.outputs, c.effects, signer).use { witness ->
                witness.validateFor(c.preparation)
                val raw = witness.exportBytes()
                val names = f.case(kind).getJSONArray("secret_names")
                val values = List(names.length()) { names.getString(it) }.mapIndexed { index, name -> name to BigInteger(1, raw.copyOfRange(12 + (23 + index) * 32, 12 + (24 + index) * 32)) }.toMap()
                raw.fill(0)
                assertEquals(c.preparation.publicInputs.circuit.secretFieldCount, values.size)
                assertEquals(BigInteger(1, c.preparation.envelope.nonce), values["Random_Nonce"])
                assertEquals(if (kind == AuditKind.DEPOSIT) 0 else 1, signatures)
                when (kind) {
                    AuditKind.DEPOSIT -> { assertEquals(BigInteger(1, core.noteCommitment(c.outputs.single()).toByteArray()), values["Commitment"]); assertEquals(c.outputs[0].randomness, values["Randomness"]) }
                    AuditKind.WITHDRAW -> { assertEquals(c.inputs[0].note.randomness, values["Randomness"]); assertEquals(BigInteger(1, c.inputs[0].merklePath.siblings[0].toByteArray()), values["Path_0"]) }
                    AuditKind.TRANSFER -> { assertEquals(c.inputs[0].note.amount.value, values["InputAmounts_0"]); assertEquals(BigInteger.ONE, values["InputPathHelpers_1_0"]); assertEquals(c.outputs[1].amount.value, values["OutputAmounts_1"]) }
                    AuditKind.BATCH_TRANSFER -> {
                        assertEquals(c.inputs[0].note.receiverSpendPubKeyX, values["InputSpendPubKeys_15_A_X"])
                        assertEquals(c.inputs[0].note.receiverViewPubKeyY, values["OutputViewPubKeys_31_A_Y"])
                        assertEquals(BigInteger.ZERO, values["InputPathHelpers_15_31"]); assertEquals(BigInteger.ZERO, values["OutputAmounts_31"])
                        assertEquals(BigInteger.ZERO, values["FullDisclosureBlindings_31"])
                    }
                }
                AuditFieldProofRequest.create(c.preparation, witness).use { request ->
                    val body = AuditFieldProofJson.encode(request)
                    try {
                        val source = java.io.File(requireNotNull(System.getProperty("clairveil.mainSources")))
                        val directory = java.io.File(source, "../../../build/v2-witness-checks").canonicalFile
                        check(directory.isDirectory || directory.mkdirs())
                        val temporary = java.io.File.createTempFile("audit-", ".json.tmp", directory)
                        temporary.writeBytes(body)
                        java.nio.file.Files.move(temporary.toPath(), java.io.File(directory, "${kind.name}.json").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                        exportAuditPreparationFixture(c.preparation, directory)
                    } finally { body.fill(0) }
                }
            }
        }
    }

    @Test
    fun wrongPathIndexMissingSignerAndChangedNoteCannotBuildAWitness(): Unit = runBlocking {
        val f = V2ProofFixture()
        normal(f, AuditKind.WITHDRAW).use { c ->
            val input = c.inputs.single()
            val wrong = input.copy(merklePath = input.merklePath.copy(pathHelper = List(32) { 1 }))
            assertThrows(Exception::class.java) { runBlocking { JvmAuditWitnessBuilder().build(c.preparation, listOf(wrong), c.outputs, c.effects) } }
            assertThrows(Exception::class.java) { runBlocking { JvmAuditWitnessBuilder().build(c.preparation, c.inputs, c.outputs, c.effects) } }
        }
        normal(f, AuditKind.DEPOSIT).use { c ->
            assertThrows(Exception::class.java) { runBlocking { JvmAuditWitnessBuilder().build(c.preparation, c.inputs, listOf(c.outputs.single().copy(amount = BaseUnits.of(1))), c.effects) } }
        }
    }
}
