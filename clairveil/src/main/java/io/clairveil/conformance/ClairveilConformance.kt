package io.clairveil.conformance

import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import org.json.JSONObject
import java.io.File

public enum class ClairveilConformanceFixture(public val fileName: String) {
    PRIVACY_WALLET_GOLDEN_VECTORS("privacy_wallet_golden_vectors.json"),
    PRIVACY_BROWSER_SIGNER_PROVIDER_CONTRACT("privacy_browser_signer_provider_contract.json"),
    PRIVACY_WALLET_READONLY_REFERENCE_BUNDLE("privacy_wallet_readonly_reference_bundle.json"),
    PRIVACY_PROVER_EXAMPLE_BUNDLE("privacy_prover_example_bundle.json"),
    PRIVACY_PROVER_HTTP_API_CONTRACT("privacy_prover_http_api_contract.json"),
    PRIVACY_DEPOSIT_PROVER_CONTRACT("privacy_deposit_prover_contract.json"),
    PRIVACY_RELAY_WITHDRAW_CONTRACT("privacy_relay_withdraw_contract.json"),
    PRIVACY_NOTE_RESERVATION_CONTRACT("privacy_note_reservation_contract.json"),
    PRIVACY_SEND_CAPABLE_REFERENCE_FLOW("privacy_send_capable_reference_flow.json"),
    PRIVACY_NOTE_V1_CONTRACT("privacy_note_v1_contract.json"),
    PRIVACY_DISCLOSURE_BLINDING_V1_CONTRACT("privacy_disclosure_blinding_v1_contract.json"),
    PRIVACY_BATCH_JOINSPLIT_V1_CONTRACT("privacy_batch_joinsplit_v1_contract.json"),
    PRIVACY_BATCH_TRANSFER_V1_CONTRACT("privacy_batch_transfer_v1_contract.json")
}

public data class LoadedConformanceFixture(
    public val fixture: ClairveilConformanceFixture,
    public val json: JSONObject,
    public val rawJson: String
)

public data class ConformanceFixtureSet(
    public val fixtures: Map<ClairveilConformanceFixture, LoadedConformanceFixture>
) {
    public operator fun get(fixture: ClairveilConformanceFixture): LoadedConformanceFixture =
        fixtures[fixture]
            ?: throw ClairveilException(
                ClairveilErrorCode.SCHEMA_VALIDATION_FAILED,
                "Missing conformance fixture ${fixture.fileName}"
            )
}

public object ClairveilConformanceLoader {
    public fun loadDirectory(directory: File): ConformanceFixtureSet {
        if (!directory.isDirectory) {
            throw ClairveilException(
                ClairveilErrorCode.SCHEMA_VALIDATION_FAILED,
                "Conformance fixture directory does not exist: ${directory.absolutePath}"
            )
        }
        val loaded = ClairveilConformanceFixture.entries.associateWith { fixture ->
            loadFile(fixture, File(directory, fixture.fileName))
        }
        return ConformanceFixtureSet(loaded)
    }

    public fun loadFile(fixture: ClairveilConformanceFixture, file: File): LoadedConformanceFixture {
        if (!file.isFile) {
            throw ClairveilException(
                ClairveilErrorCode.SCHEMA_VALIDATION_FAILED,
                "Conformance fixture does not exist: ${file.absolutePath}"
            )
        }
        val raw = file.readText(Charsets.UTF_8)
        val json = try {
            JSONObject(raw)
        } catch (e: Exception) {
            throw ClairveilException(
                ClairveilErrorCode.SCHEMA_VALIDATION_FAILED,
                "Conformance fixture is not valid JSON: ${file.absolutePath}",
                e
            )
        }
        return LoadedConformanceFixture(fixture = fixture, json = json, rawJson = raw)
    }
}
