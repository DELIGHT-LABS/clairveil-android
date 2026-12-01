package io.clairveil.sample.maroo

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.Amount128
import io.clairveil.core.audit.v2.AuditContextV2
import io.clairveil.core.encoding.Hex
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.query.CircuitIdentity
import io.clairveil.core.query.CircuitSetIdentity
import io.clairveil.core.runtime.V2RuntimeTrust
import io.clairveil.core.types.Bytes32
import io.clairveil.evm.ClairveilEvmClient
import io.clairveil.evm.rpc.EvmCall
import io.clairveil.evm.rpc.JavaNetEvmRpcClient
import io.clairveil.evm.signing.EvmSigner
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.prover.v2.AuditVerifierArtifacts
import io.clairveil.prover.v2.HttpAuditFieldProver
import io.clairveil.query.rest.HttpClairveilPrivacyApi
import io.clairveil.query.rest.PrivacyRestConfig
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.sample.data.SampleCrypto
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.wallet.ClairveilProving
import io.clairveil.wallet.ClairveilStorage
import io.clairveil.wallet.JvmClairveilCryptography
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject

internal object MarooTestnet {
    private val abi = MarooPrivacyAbi.testnet
    private val deployment = abi.deployment
    private val rpc = JavaNetEvmRpcClient("https://rpc-testnet.maroo.io")
    private val queries = HttpClairveilPrivacyApi(PrivacyRestConfig("https://api-testnet.maroo.io", deployment.privacyChainId))

    // Recorded from the deployed audit configuration. A new setup requires a reviewed pin update.
    private val vkHashes = mapOf(
        AuditFieldCircuit.DEPOSIT to "d16de8aa67da20affe2e6e5265e5354273c7ef8221c551966d52c495651db744",
        AuditFieldCircuit.WITHDRAW to "27b27000c3fabf44ea2c712ddaf6e84c9d3d2d62306c3dfb74f23a7ab1cbc1a1",
        AuditFieldCircuit.TRANSFER to "d588ccb261476dd1a8848653cc25b38b51f40e1fe253f5204a01cc5e29a86d2c",
        AuditFieldCircuit.BATCH_TRANSFER to "098b563e4a6520b2e1ff43fc88fa0321e6c270794e08125ae83e9f72bd9f07bb"
    )
    val trust = V2RuntimeTrust(
        deployment.privacyChainId,
        Bytes32.from(Base64.decode("AH3h3Sop9l39lOsgUUMypJV65En0TE061r0e5EsEKFs=")),
        22614557L,
        CircuitSetIdentity(
            "v1",
            AuditContextV2.CIRCUIT_SET_ID,
            "BN254",
            AuditFieldCircuit.entries.map {
                CircuitIdentity(it.circuitId, vkHashes.getValue(it), it.publicInputSchemaSha256)
            }
        )
    )

    const val HISTORICAL_HASH = "0xa5a31130d2abc491cff263887ca7687a99a629a7e8974da36e532e151dc26782"
    const val HISTORICAL_BLOCK = 22691117L
    const val HISTORICAL_SENDER = "0x652f9450F1093a01cb4f8D1E0537356bbCa8De3d"
    const val HISTORICAL_VALUE = "50000000000000000000"
    const val HISTORICAL_INPUT_SHA256 = "2570303722bd8153c7e83c916b29d8dcbf8ef1429b2e871311f076e2b5b048d4"

    suspend fun replayDeposit() {
        require(rpc.getChainId() == deployment.evmChainId) { "Unexpected EVM network" }
        val data = requireNotNull(rpc.getTransactionInput(HISTORICAL_HASH)) { "Historical deposit unavailable" }
        require(Hex.encode(SampleCrypto.sha256(data)) == HISTORICAL_INPUT_SHA256) { "Historical calldata differs from the recorded deposit" }
        val call = EvmCall(deployment.address, HISTORICAL_VALUE, data, gasLimit = 3797203L)
        abi.validateSimulation(rpc.simulateAt(HISTORICAL_SENDER, call, "0x" + (HISTORICAL_BLOCK - 1).toString(16)))
    }

    fun client(signer: EvmSigner) = ClairveilEvmClient(deployment, rpc, signer, abi, queries)

    /** The app imports public verifier files. Proving keys stay on the operator's prover. */
    class SimulationProfile private constructor(
        val sender: String,
        val amount: Amount128,
        val proverOrigin: String,
        val artifacts: AuditVerifierArtifacts,
        val prover: HttpAuditFieldProver
    ) {
        companion object {
            fun parse(raw: ByteArray): SimulationProfile {
                require(raw.size in 1..2097152) { "Maroo profile exceeds size limit" }
                val json = JSONObject(raw.toString(Charsets.UTF_8))
                require(json.getString("schema_version") == "clairveil.sample.maroo.simulation.v1")
                val sender = json.getString("sender")
                require(sender.matches(Regex("0x[0-9a-fA-F]{40}")))
                val amount = Amount128.parse(json.getString("amount_atokrw"))
                val origin = json.getString("prover_origin").trimEnd('/')
                val keys = json.getJSONObject("verifying_keys")
                val artifacts = AuditVerifierArtifacts.load(
                    Base64.decode(json.getString("manifest_base64")),
                    trust.circuitIdentity,
                    AuditFieldCircuit.entries.associateWith { Base64.decode(keys.getString(it.circuitId)) },
                    allowDevelopmentArtifacts = true
                )
                val token = if (json.has("prover_token")) {
                    json.getString("prover_token").also {
                        require(it.isNotBlank() && it.all { ch -> ch.code in 33..126 }) { "Invalid prover token" }
                    }
                } else {
                    null
                }
                val prover = HttpAuditFieldProver(origin, authTokenProvider = { token }, timeoutMillis = 600000)
                return SimulationProfile(sender, amount, origin, artifacts, prover)
            }
        }
    }

    private fun simulationSender(address: String) = object : EvmSigner {
        override suspend fun address() = address
        override suspend fun chainId() = deployment.evmChainId
        override suspend fun signTransaction(call: EvmCall): ByteArray = error("Simulation only")
    }

    suspend fun simulateDeposit(profile: SimulationProfile, signer: EvmSigner = simulationSender(profile.sender)) {
        require(rpc.getChainId() == deployment.evmChainId && signer.chainId() == deployment.evmChainId) { "Unexpected EVM network" }
        require(signer.address().equals(profile.sender, true)) { "EVM signer differs from simulation sender" }
        require(rpc.getBalanceWei(profile.sender) >= profile.amount.value) { "Sender has insufficient testnet balance for this simulation" }
        val proving = ClairveilProving(
            profile.prover,
            profile.artifacts,
            JvmClairveilCryptography.forDevelopmentOnly()
        )
        val key = SampleCrypto.randomBytes(32)
        val storage = try {
            ClairveilStorage(InMemoryClairveilNoteStore(), InMemoryClairveilNoteReservationStore(), key) { PrivacySubmissionObserver.untracked }
        } finally { key.fill(0) }
        storage.use {
            val material = RootSeed.random().use { ClairveilCore().derivePrivacyMaterial(it) }
            material.use {
                val wallet = client(signer).wallet(trust, material, storage, proving)
                val expiry = System.currentTimeMillis() / 1000 + 900
                wallet.prepareDeposit(abi.asset, profile.amount.toBaseUnits(), expiry).use { prepared ->
                    prepared.proof.requireFresh(profile.artifacts.snapshot(wallet.runtime()), System.currentTimeMillis() / 1000)
                    require(signer.chainId() == deployment.evmChainId && signer.address().equals(profile.sender, true)) { "EVM signer changed" }
                    val call = abi.encode(prepared.proof, profile.sender)
                    abi.validateSimulation(rpc.simulate(profile.sender, call))
                }
            }
        }
    }
}
