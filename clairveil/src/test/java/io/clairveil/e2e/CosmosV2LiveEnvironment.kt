package io.clairveil.e2e

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.account.RootSeed
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.encoding.Bech32
import io.clairveil.core.encoding.Hex
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.query.CircuitIdentity
import io.clairveil.core.query.CircuitSetIdentity
import io.clairveil.core.runtime.V2RuntimeTrust
import io.clairveil.core.types.Bytes32
import io.clairveil.cosmos.ClairveilCosmosClient
import io.clairveil.cosmos.config.ClairveilCosmosConfig
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.prover.v2.AuditFieldProver
import io.clairveil.prover.v2.AuditProvingFiles
import io.clairveil.prover.v2.AuditVerifierArtifacts
import io.clairveil.prover.v2.HttpAuditFieldProver
import io.clairveil.prover.v2.OnDeviceAuditFieldProver
import io.clairveil.query.rest.JavaNetPrivacyHttpTransport
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.wallet.ClairveilProving
import io.clairveil.wallet.ClairveilReservationIndex
import io.clairveil.wallet.ClairveilStorage
import io.clairveil.wallet.ClairveilTransactionRecord
import io.clairveil.wallet.JvmClairveilCryptography
import org.json.JSONObject
import java.io.File
import java.math.BigInteger
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.Base64
import java.util.UUID

internal class CosmosV2LiveEnvironment : AutoCloseable {
    val root = File(requireNotNull(System.getenv("CLAIRVEIL_COSMOS_E2E_DIR")) { "Run tools/cosmos-v2-e2e.sh up, then test" })
    private val endpoints = JSONObject(root.resolve("endpoints.json").readText())
    private val audit = JSONObject(root.resolve("audit-config.json").readText())
    private val keys = JSONObject(root.resolve("wallets.json").readText())
    val results = root.resolve("runs/${UUID.randomUUID()}").also { check(it.mkdirs()) }
    val rest = origin(endpoints.getString("rest"))
    val config = ClairveilCosmosConfig(rest, audit.getString("chain_id"), "clair", denom = "uclair", feeAmount = "10000uclair", gasLimit = 50000000)
    private val artifactDir = File(endpoints.getString("artifacts"))
    private val manifest = artifactDir.resolve("privacy_zk_manifest.json").readBytes()
    private val identity = audit.getJSONObject("circuit_set_identity").let { id ->
        val rows = id.getJSONArray("circuits")
        CircuitSetIdentity(
            id.getString("schema_version"),
            id.getString("circuit_set_id"),
            id.getString("curve"),
            List(rows.length()) { i ->
                val row = rows.getJSONObject(i)
                CircuitIdentity(row.getString("circuit_id"), row.getString("verifying_key_sha256"), row.getString("public_input_schema_sha256"))
            }
        )
    }
    val trust = V2RuntimeTrust(config.chainId, Bytes32.from(Base64.getDecoder().decode(audit.getString("network_nonce32"))), 1, identity)
    private fun file(circuit: AuditFieldCircuit, suffix: String): File = artifactDir.resolve("privacy_${circuit.circuitId.replace('-', '_')}_$suffix.bin")
    private val artifacts = AuditVerifierArtifacts.load(manifest, identity, AuditFieldCircuit.entries.associateWith { file(it, "vk").readBytes() }, allowDevelopmentArtifacts = true)
    val prover: AuditFieldProver = if (endpoints.has("prover")) {
        HttpAuditFieldProver(origin(endpoints.getString("prover")), timeoutMillis = 600000)
    } else {
        OnDeviceAuditFieldProver(artifacts, Bytes32.fromHex(endpoints.getString("manifest_sha256"))) { AuditProvingFiles(file(it, "r1cs"), file(it, "pk")) }
    }
    val proving = ClairveilProving(prover, artifacts, JvmClairveilCryptography.forDevelopmentOnly())
    private val materials = mutableListOf<PrivacyMaterial>()
    private val storage = mutableListOf<ClairveilStorage>()

    init { require(config.chainId.startsWith("android-v2-e2e-")) { "Only disposable localnet identities are allowed" } }

    fun address(role: String): String = if (role.endsWith("_recipient")) {
        Bech32.encode("clair", CryptoPrimitives.sha256("${results.name}:$role".encodeToByteArray()).copyOf(20))
    } else {
        keys.getJSONObject(role).getString("address")
    }
    fun signer(role: String): LocalCosmosSigner = LocalCosmosSigner(keys.getJSONObject(role).getString("private_key_hex"), address(role))
    fun client(signer: LocalCosmosSigner): ClairveilCosmosClient = ClairveilCosmosClient(config, signer)
    fun material(role: String): PrivacyMaterial {
        val secret = Hex.decode(keys.getJSONObject(role).getString("private_key_hex"))
        val seed = CryptoPrimitives.sha256("clairveil.disposable.e2e:${results.name}".encodeToByteArray() + secret)
        secret.fill(0)
        return try { RootSeed.fromBytes(seed).use { ClairveilCore().derivePrivacyMaterial(it) }.also { materials += it } } finally { seed.fill(0) }
    }
    fun storage(role: String, notes: InMemoryClairveilNoteStore, reservations: InMemoryClairveilNoteReservationStore): ClairveilStorage =
        ClairveilStorage(notes, ClairveilReservationIndex(reservations, CryptoPrimitives.sha256("$role:${config.chainId}".encodeToByteArray()))) { intent ->
            observer(role, intent.operationId, intent)
        }.also { storage += it }

    fun observer(role: String, operation: String, intent: ClairveilTransactionRecord? = null): PrivacySubmissionObserver = object : PrivacySubmissionObserver {
        private val path = results.resolve("$role-${UUID.randomUUID()}.journal").toPath()
        private fun record(phase: String, hash: String) {
            val row = JSONObject().put("operation", operation).put("phase", phase).put("tx_hash", hash)
            if (intent != null) row.put("action", intent.action.name).put("payload_hash", intent.payloadHash).put("expires", intent.expiresAtUnix)
            val bytes = row.toString().plus("\n").encodeToByteArray()
            FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
        }
        init { if (intent != null) record("proof_ready", "") }
        override suspend fun beforeBroadcast(signedTransaction: ByteArray, expectedTxHash: String) {
            check(Hex.encode(CryptoPrimitives.sha256(signedTransaction)).equals(expectedTxHash, true))
            record("before_broadcast", expectedTxHash)
        }
        override suspend fun accepted(txHash: String) { record("accepted", txHash) }
    }

    suspend fun get(path: String): JSONObject = JSONObject(JavaNetPrivacyHttpTransport().get(rest + path, 30000))
    suspend fun balance(role: String): BigInteger = get("/cosmos/bank/v1beta1/balances/${address(role)}/by_denom?denom=uclair")
        .getJSONObject("balance").getString("amount").toBigInteger()
    suspend fun receipt(hash: String): JSONObject = get("/cosmos/tx/v1beta1/txs/$hash").getJSONObject("tx_response")
    override fun close() { storage.forEach { it.close() }; materials.forEach { it.close() } }
    private fun origin(value: String): String {
        val uri = URI(value)
        require(uri.scheme == "http" && uri.host == "127.0.0.1" && uri.port > 0 && uri.rawPath.isNullOrEmpty() && uri.rawQuery == null && uri.rawUserInfo == null && uri.rawFragment == null)
        return value
    }
}
