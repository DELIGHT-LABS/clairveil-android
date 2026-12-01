// Prepare disposable development accounts funded by this local genesis.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const crypto = require("node:crypto");

const { writeProfile } = require("./private-output.cjs");
const [lab, output] = process.argv.slice(2);
assert(lab && process.argv.length <= 4, "Usage: node tools/maroo-wallet-profile.cjs LOCAL_CHAIN_DIR [PRIVATE_OUTPUT.json]");
const read = file => fs.readFileSync(path.join(lab, file));
const genesis = JSON.parse(read("node/config/genesis.json"));
assert.equal(genesis.chain_id, "maroo-1");
assert(/^evm-chain-id\s*=\s*815\s*$/m.test(read("node/config/app.toml")));
const privacy = genesis.app_state.privacy;
assert(privacy.asset_registry.some(asset => asset.canonical_denom === "aokrw"));
const manifestRaw = read("artifacts/privacy_zk_manifest.json");
const manifest = JSON.parse(manifestRaw);
assert.equal(manifest.development_only, true);
assert.deepEqual(manifest.circuit_set_identity, privacy.circuit_set_identity);
const verifyingKeys = {};
const descriptors = manifest.artifacts.filter(a => a.artifact_type === "verifying_key");
assert.equal(descriptors.length, 4);
for (const item of descriptors) {
    assert(/^[a-z0-9-]+$/.test(item.circuit_id));
    assert.equal(item.filename, "privacy_" + item.circuit_id.replaceAll("-", "_") + "_vk.bin");
    const raw = read(path.join("artifacts", item.filename));
    assert.equal(crypto.createHash("sha256").update(raw).digest("hex"), item.sha256);
    verifyingKeys[item.circuit_id] = raw.toString("base64");
}
assert.equal(Object.keys(verifyingKeys).length, 4);
const source = read("maroo/local_node.sh").toString();
const fixtures = [...source.matchAll(/^\s*# dev([012]) address (0x[0-9a-f]{40}) \| (maroo1[a-z0-9]+)\r?\n\s*# dev\1's private key: (?:0x)?([0-9a-f]{64})[ \t]*(?:#[^\r\n]*)?$/gim)];
const accounts = ["alice", "bob", "relayer"].map((id, i) => {
    const row = fixtures.find(m => Number(m[1]) === i);
    assert(row, "Missing documented Maroo development account " + i);
    const balance = genesis.app_state.bank.balances.find(b => b.address === row[3]);
    assert(balance?.coins.some(c => c.denom === "aokrw" && BigInt(c.amount) > 0n), "Unfunded genesis account " + i);
    return { id, label: ["Alice", "Bob", "Local relayer"][i], address: row[2].toLowerCase(), private_key_hex: row[4] };
});
const profile = {
    schema_version: "clairveil.sample.local.v1", development_only: true, transport: "maroo-local-evm",
    chain: { id: genesis.chain_id, network_nonce_base64: privacy.network_nonce32, initial_height: privacy.initial_height,
        prefix: "maroo", shielded_prefix: "clairs", denom: "aokrw", symbol: "OKRW", display_exponent: 18,
        fee_amount: "200000000000000000000aokrw", gas_limit: 10000000 },
    endpoints: { rest: "http://127.0.0.1:1317", prover: "http://127.0.0.1:28080" },
    manifest_base64: manifestRaw.toString("base64"), verifying_keys: verifyingKeys, accounts
};
writeProfile(output, "maroo-wallet-profile.json", JSON.stringify(profile));
