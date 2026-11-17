# Android EVM Integration

Use the common [wallet API](WALLET_API.md) and [EVM V2 adapter contract](EVM_PRECOMPILE.md).
The former V1-specific wallet/precompile examples have been removed with their runtime implementations.

Configure authenticated deployment/network/artifact pins, a chain-aware host signer, common snapshot-capable
queries, a reviewed V2 ABI adapter, durable encrypted stores/journals and trusted proving.
Neither a testnet address nor endpoint is embedded in the library.

One transaction is prepared per approval. Scan-derived notes and explicit unspent evidence determine available
balance. Zero-note and consolidation transactions are user-paid. Only final withdrawal can be exported for relay.
Confirm the real V2 deployment before using this SDK; a previous Maroo V1 deployment is not automatically supported.

For exact responsibilities, migration and outstanding production/live validation, follow the linked guides.
