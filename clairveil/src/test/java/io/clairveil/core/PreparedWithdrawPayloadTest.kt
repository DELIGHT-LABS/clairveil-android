package io.clairveil.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreparedWithdrawPayloadTest {
    @Test
    fun computesRelayWithdrawFixtureHash() {
        val payload = PreparedWithdrawPayload(
            proofHex = RELAY_PROOF_HEX,
            rootHex = "000000000000000000000000000000000000000000000000000000000000038d",
            nullifierHex = "0fd094d2238026b61f4c4c62bea85131ce3ab9ce56ec8a410a4e114837ef632d",
            amount = "10uclair",
            recipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )

        assertEquals("972f31750697a211cdcd8966166b3ecfa2952e6de209167e33fd179a724bd45a", payload.payloadHash)
        assertEquals("uclair", payload.denom())
        assertEquals(BaseUnits.of(10), payload.amountBaseUnits())
        assertEquals(Bytes32.SIZE, payload.root().toByteArray().size)
        assertEquals(Bytes32.SIZE, payload.nullifier().toByteArray().size)
        assertEquals("clair", payload.recipientPrefix())
        assertEquals(20, payload.recipientBytes().size)
    }

    @Test
    fun roundTripsJsonAndValidatesMetadata() {
        val payload = PreparedWithdrawPayload(
            proofHex = RELAY_PROOF_HEX,
            rootHex = "000000000000000000000000000000000000000000000000000000000000038d",
            nullifierHex = "0d2d3f51155ccf6e297e19c7d0ec2cb730a8b4613ba80182776ff94c6dd94213",
            amount = "10uclair",
            recipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )

        val decoded = PreparedWithdrawPayload.fromJson(payload.toJson(indentSpaces = 2))

        assertEquals(
            payload,
            decoded.validate(
                nowUnix = 1_000L,
                expectedChainId = "clairveil-local-1",
                expectedDenom = "uclair",
                expectedRecipientPrefix = "clair"
            )
        )
    }

    @Test(expected = ClairveilException::class)
    fun rejectsPayloadAtExactExpiryBoundary() {
        PreparedWithdrawPayload(
            proofHex = RELAY_PROOF_HEX,
            rootHex = "000000000000000000000000000000000000000000000000000000000000038d",
            nullifierHex = "0d2d3f51155ccf6e297e19c7d0ec2cb730a8b4613ba80182776ff94c6dd94213",
            amount = "10uclair",
            recipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        ).validate(nowUnix = 4_102_448_400L)
    }

    @Test(expected = ClairveilException::class)
    fun rejectsTamperedPayloadHash() {
        val payload = PreparedWithdrawPayload(
            proofHex = RELAY_PROOF_HEX,
            rootHex = "000000000000000000000000000000000000000000000000000000000000038d",
            nullifierHex = "0d2d3f51155ccf6e297e19c7d0ec2cb730a8b4613ba80182776ff94c6dd94213",
            amount = "10uclair",
            recipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )

        PreparedWithdrawPayload.fromJson(payload.toJson().replace(payload.payloadHash, "0".repeat(64))).validate(nowUnix = 1_000L)
    }

    @Test(expected = ClairveilException::class)
    fun rejectsRecipientPrefixMismatch() {
        PreparedWithdrawPayload(
            proofHex = RELAY_PROOF_HEX,
            rootHex = "000000000000000000000000000000000000000000000000000000000000038d",
            nullifierHex = "0d2d3f51155ccf6e297e19c7d0ec2cb730a8b4613ba80182776ff94c6dd94213",
            amount = "10uclair",
            recipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        ).validate(nowUnix = 1_000L, expectedRecipientPrefix = "test")
    }

    @Test(expected = ClairveilException::class)
    fun rejectsInvalidProofHex() {
        PreparedWithdrawPayload(
            proofHex = "zz",
            rootHex = "000000000000000000000000000000000000000000000000000000000000038d",
            nullifierHex = "0d2d3f51155ccf6e297e19c7d0ec2cb730a8b4613ba80182776ff94c6dd94213",
            amount = "10uclair",
            recipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )
    }

    @Test(expected = ClairveilException::class)
    fun rejectsNonCanonicalProofHex() {
        PreparedWithdrawPayload(
            proofHex = "0x010203",
            rootHex = "000000000000000000000000000000000000000000000000000000000000038d",
            nullifierHex = "0d2d3f51155ccf6e297e19c7d0ec2cb730a8b4613ba80182776ff94c6dd94213",
            amount = "10uclair",
            recipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )
    }

    @Test(expected = ClairveilException::class)
    fun rejectsNonCanonicalPayloadHash() {
        val payload = PreparedWithdrawPayload(
            proofHex = "010203",
            rootHex = "000000000000000000000000000000000000000000000000000000000000038d",
            nullifierHex = "0d2d3f51155ccf6e297e19c7d0ec2cb730a8b4613ba80182776ff94c6dd94213",
            amount = "10uclair",
            recipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )

        PreparedWithdrawPayload.fromJson(
            payload.toJson().replace(payload.payloadHash, payload.payloadHash.uppercase())
        )
    }

    @Test(expected = ClairveilException::class)
    fun rejectsNonCanonicalRecipient() {
        PreparedWithdrawPayload(
            proofHex = "010203",
            rootHex = "000000000000000000000000000000000000000000000000000000000000038d",
            nullifierHex = "0d2d3f51155ccf6e297e19c7d0ec2cb730a8b4613ba80182776ff94c6dd94213",
            amount = "10uclair",
            recipient = "CLAIR1QGPQYQSZQGPQYQSZQGPQYQSZQGPQYQSZ378U48",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )
    }

    @Test(expected = ClairveilException::class)
    fun rejectsNonCanonicalAmount() {
        PreparedWithdrawPayload(
            proofHex = "010203",
            rootHex = "000000000000000000000000000000000000000000000000000000000000038d",
            nullifierHex = "0d2d3f51155ccf6e297e19c7d0ec2cb730a8b4613ba80182776ff94c6dd94213",
            amount = " 10uclair",
            recipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )
    }

    @Test
    fun payloadHashMatchesWithdrawPayloadHelper() {
        val core = ClairveilCore()
        val material = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { 1 }), "clairs")
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(10), material.shieldedAddress)
        val input = TransferInput(
            assetId = AssetId("uclair"),
            amount = BaseUnits.of(10),
            commitment = core.noteCommitment(note),
            nullifier = core.nullifier(note, material),
            merklePath = MerklePath(root = Bytes32.from(ByteArray(Bytes32.SIZE) { 2 }), siblings = emptyList(), leafIndex = 0),
            note = note
        )
        val withdraw = WithdrawPayload(
            root = input.merklePath.root,
            input = input,
            transparentRecipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            assetDenom = "uclair",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )
        val proof = byteArrayOf(1, 2, 3)

        assertTrue(PayloadHasher.finalWithdrawPayloadHash(withdraw, proof).toHex().isNotBlank())
        assertEquals(
            PreparedWithdrawPayload.fromWithdrawPayload(withdraw, proof).payloadHash,
            PayloadHasher.finalWithdrawPayloadHash(withdraw, proof).toHex()
        )
    }

    private companion object {
        private const val RELAY_PROOF_HEX =
            "4000000000000000000000000000000000000000000000000000000000000000400000000000000000" +
                "0000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
                "0000000000000000000000000000400000000000000000000000000000000000000000000000000000" +
                "0000000000000000004000000000000000000000000000000000000000000000000000000000000000"
    }
}
