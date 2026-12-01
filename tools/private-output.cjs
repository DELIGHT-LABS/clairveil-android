// Keep local wallet material out of both Git and Android source/asset directories.
const fs = require("node:fs");
const path = require("node:path");

const root = fs.realpathSync(path.join(__dirname, ".."));
const privateDir = path.join(root, ".clairveil-private");
const generatedDir = path.join(root, "clairveil", "build");
const inside = (p, base) => p === base || p.startsWith(base + path.sep);

function resolved(p) {
    if (fs.lstatSync(p, { throwIfNoEntry: false })) return fs.realpathSync(p);
    return path.join(resolved(path.dirname(p)), path.basename(p));
}

function privateLocation(input) {
    const dest = path.resolve(input);
    const real = resolved(dest);
    for (const p of [dest, real]) {
        if (inside(p, root) && !inside(p, privateDir) && !inside(p, generatedDir)) {
            throw new Error("Use .clairveil-private/, clairveil/build/ or a private directory outside this checkout");
        }
    }
    if (inside(dest, root) && !inside(real, root)) throw new Error("Private output directory points outside this checkout");
    return dest;
}

function writeProfile(output, fallback, data, replace = false) {
    const dest = privateLocation(output || path.join(privateDir, fallback));
    const parent = path.dirname(dest);
    fs.mkdirSync(parent, { recursive: true, mode: 0o700 });
    if (!replace) {
        fs.writeFileSync(dest, data, { mode: 0o600, flag: "wx" });
    } else {
        // Refresh the generated Cosmos profile atomically; never follow an existing file or link for writing.
        const prev = fs.lstatSync(dest, { throwIfNoEntry: false });
        if (prev && !prev.isFile()) throw new Error("Not a regular profile file");
        const scratch = fs.mkdtempSync(path.join(parent, ".profile-"));
        try {
            const next = path.join(scratch, "new");
            fs.writeFileSync(next, data, { mode: 0o600, flag: "wx" });
            fs.renameSync(next, dest);
        } finally {
            fs.rmSync(scratch, { recursive: true, force: true });
        }
    }
    return dest;
}

module.exports = { privateLocation, writeProfile };
if (require.main === module) process.argv.slice(2).forEach(privateLocation);
