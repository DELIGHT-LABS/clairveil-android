# Module Boundaries

Distribution remains one Gradle library module, `:clairveil`, and one `io.clairveil:clairveil-android` AAR.
This change does not add independently published modules or force a database/DI framework on consumers.

## Dependency Direction

```text
core
  <- query / storage / prover
  <- reservation (storage + core)
  <- operation (reservation + storage + prover + core)
  <- wallet (query + operation + shared contracts)
  <- cosmos OR evm
```

The two chain clients return the same `ClairveilWallet`.
Shared selection, scan, reservation, proving and verification are implemented once.
A chain adapter only connects the public effect to its signing/broadcast surface.

`verifySdkBoundaries` compiles shared sources with no chain sources, then Cosmos and EVM independently against
those classes. Architecture tests also enforce dependency direction and ban legacy privacy runtime paths.
For a future core/Cosmos or core/EVM distribution, the shared SDK boundary can be extracted independently;
the exact publication split is not introduced prematurely here. Native proof engine sources are isolated under
`clairveil/native/auditverifier`; they depend on pinned gnark, not a chain or Android wallet.

See [architecture](ARCHITECTURE.md), [packages](PACKAGE_LAYOUT.md) and [wallet API](WALLET_API.md).
