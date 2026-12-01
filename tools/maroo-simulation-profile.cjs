// Build the Android simulation profile from operator-supplied public verifier files.
const assert = require("node:assert/strict");
const crypto = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");

const { writeProfile } = require("./private-output.cjs");
const [directory, origin, sender, amount, destination] = process.argv.slice(2);
assert(process.argv.length === 6 || process.argv.length === 7,
    "Usage: node tools/maroo-simulation-profile.cjs ARTIFACT_DIR PROVER_ORIGIN SENDER AMOUNT_ATOKRW [PRIVATE_OUTPUT.json]");
const prover = new URL(origin);
const loopback = prover.protocol === "http:" && ["localhost", "127.0.0.1", "[::1]"].includes(prover.hostname);
assert((prover.protocol === "https:" || loopback) && !prover.username && !prover.password &&
    prover.pathname === "/" && !prover.search && !prover.hash, "Use HTTPS or a local development prover");
assert(/^0x[0-9a-fA-F]{40}$/.test(sender), "Invalid EVM sender");
assert(/^(0|[1-9][0-9]{0,38})$/.test(amount) && BigInt(amount) < 2n ** 128n, "Invalid uint128 amount");

const manifest = fs.readFileSync(path.join(directory, "privacy_zk_manifest.json"));
const parsed = JSON.parse(manifest);
assert.equal(parsed.development_only, true, "Expected a v0.6.1 development manifest");
const verifyingKeys = {};
const descriptors = parsed.artifacts.filter(item => item.artifact_type === "verifying_key");
assert.equal(descriptors.length, 4);
for (const item of descriptors) {
    assert(/^[a-z0-9-]+$/.test(item.circuit_id));
    assert.equal(item.filename, "privacy_" + item.circuit_id.replaceAll("-", "_") + "_vk.bin");
    const vk = fs.readFileSync(path.join(directory, item.filename));
    assert.equal(crypto.createHash("sha256").update(vk).digest("hex"), item.sha256, "Verification key checksum mismatch");
    verifyingKeys[item.circuit_id] = vk.toString("base64");
}
assert.equal(Object.keys(verifyingKeys).length, 4);
const profile = JSON.stringify({
    schema_version: "clairveil.sample.maroo.simulation.v1",
    sender, amount_atokrw: amount, prover_origin: prover.origin,
    manifest_base64: manifest.toString("base64"), verifying_keys: verifyingKeys
}, null, 2);
assert(Buffer.byteLength(profile) + 1 <= 2 * 1024 * 1024, "Profile exceeds the Android import limit");
writeProfile(destination, "maroo-simulation.json", profile + "\n");
