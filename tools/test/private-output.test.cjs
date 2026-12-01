const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { execFileSync } = require("node:child_process");
const { createHash } = require("node:crypto");
const { test } = require("node:test");

function checkout(t) {
    const tmp = fs.mkdtempSync(path.join(os.tmpdir(), "clairveil-test-"));
    t.after(() => fs.rmSync(tmp, { recursive: true, force: true }));
    const root = path.join(tmp, "sdk"), tools = path.join(root, "tools");
    fs.mkdirSync(tools, { recursive: true });
    for (const script of ["private-output.cjs", "maroo-simulation-profile.cjs"]) {
        fs.copyFileSync(path.join(__dirname, "..", script), path.join(tools, script));
    }
    return { tmp, root, tools, ...require(path.join(tools, "private-output.cjs")) };
}

test("default profile is owner-only; Maroo exports do not overwrite", t => {
    const { root, writeProfile } = checkout(t);
    const file = writeProfile(undefined, "wallet.json", "old");
    assert.equal(file, path.join(fs.realpathSync(root), ".clairveil-private", "wallet.json"));
    assert.equal(fs.statSync(file).mode & 0o777, 0o600);
    assert.throws(() => writeProfile(file, "wallet.json", "new"), { code: "EEXIST" });
    assert.equal(fs.readFileSync(file, "utf8"), "old");
});

test("rejects source directories and symlinks into them, including paths not created yet", t => {
    const { tmp, root, privateLocation } = checkout(t);
    assert.throws(() => privateLocation(path.join(root, "app/src/main/assets/profile.json")));
    fs.symlinkSync(root, path.join(tmp, "link"), "dir");
    assert.throws(() => privateLocation(path.join(tmp, "link", "docs", "future", "wallet.json")));
    fs.symlinkSync(path.join(root, "tools"), path.join(root, ".clairveil-private"), "dir");
    assert.throws(() => privateLocation(path.join(root, ".clairveil-private", "wallet.json")));
});

test("Cosmos can refresh its generated profile without touching a linked target", t => {
    const { root, writeProfile } = checkout(t);
    const file = path.join(root, "clairveil/build/e2e/sample-profile.json");
    writeProfile(file, "unused", "old", true);
    writeProfile(file, "unused", "new", true);
    const link = path.join(path.dirname(file), "linked.json");
    fs.symlinkSync(file, link);
    assert.throws(() => writeProfile(link, "unused", "unexpected", true));
    assert.equal(fs.readFileSync(file, "utf8"), "new");
    assert.equal(fs.statSync(file).mode & 0o777, 0o600);
});

test("simulation generator accepts the documented command without an output argument", t => {
    const { root, tmp, tools } = checkout(t);
    const artifacts = ["deposit", "transfer", "batch", "withdraw"].map(id => {
        const bytes = Buffer.from("test-" + id), filename = "privacy_" + id + "_vk.bin";
        fs.writeFileSync(path.join(tmp, filename), bytes);
        return { artifact_type: "verifying_key", circuit_id: id, filename, sha256: createHash("sha256").update(bytes).digest("hex") };
    });
    fs.writeFileSync(path.join(tmp, "privacy_zk_manifest.json"), JSON.stringify({ development_only: true, artifacts }));
    execFileSync(process.execPath, [path.join(tools, "maroo-simulation-profile.cjs"), tmp, "https://prover.example", "0x" + "1".repeat(40), "1"], { cwd: root });
    const json = JSON.parse(fs.readFileSync(path.join(root, ".clairveil-private", "maroo-simulation.json")));
    assert.equal(json.amount_atokrw, "1");
    assert.equal(Object.keys(json.verifying_keys).length, 4);
    assert.equal(json.prover_token, undefined);
});
