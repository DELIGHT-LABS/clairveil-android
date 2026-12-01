// Creates an owner-only disposable localnet profile. Never package this file in APK assets.
const fs = require("node:fs");
const path = require("node:path");
const crypto = require("node:crypto");
const assert = require("node:assert/strict");
const state = path.resolve(process.argv[2]);
const { writeProfile } = require("./private-output.cjs");
const read = name => JSON.parse(fs.readFileSync(path.join(state, name), "utf8"));
const audit = read("audit-config.json");
const endpoints = read("endpoints.json");
const accounts = read("wallets.json");
assert(audit.chain_id.startsWith("android-v2-e2e-"), "Only disposable local chains can be provisioned");
const manifestRaw = fs.readFileSync(path.join(endpoints.artifacts, "privacy_zk_manifest.json"));
const manifest = JSON.parse(manifestRaw);
assert.equal(manifest.development_only, true);
assert.deepEqual(audit.circuit_set_identity, manifest.circuit_set_identity);
const keys = {};
for (const artifact of manifest.artifacts.filter(a => a.artifact_type === "verifying_key")) {
    assert.equal(path.basename(artifact.filename), artifact.filename);
    const raw = fs.readFileSync(path.join(endpoints.artifacts, artifact.filename));
    assert.equal(crypto.createHash("sha256").update(raw).digest("hex"), artifact.sha256);
    keys[artifact.circuit_id] = raw.toString("base64");
}
assert.equal(Object.keys(keys).length, 4);
const profile = {
    schema_version: "clairveil.sample.local.v1",
    development_only: true,
    chain: {
        id: audit.chain_id, network_nonce_base64: audit.network_nonce32,
        initial_height: audit.initial_height, prefix: "clair", shielded_prefix: "clairs",
        denom: "uclair", symbol: "CLAIR", display_exponent: 6, fee_amount: "10000uclair", gas_limit: 50000000
    },
    endpoints: { rest: endpoints.rest, prover: endpoints.prover },
    manifest_base64: manifestRaw.toString("base64"),
    verifying_keys: keys,
    accounts: ["alice", "bob", "relayer"].map(id => ({ id, label: id === "relayer" ? "Local relayer" : id[0].toUpperCase() + id.slice(1), ...accounts[id] }))
};
const output = writeProfile(process.argv[3], "sample-profile.json", JSON.stringify(profile, null, 2), true);
process.stdout.write("Prepared disposable sample profile: " + output + "\n");
