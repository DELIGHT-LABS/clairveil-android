package io.clairveil.wallet

/** One transaction and one approval. Preparation steps always use the user's chain signer. */
public enum class ClairveilTransactionAction {
    DEPOSIT, TRANSFER, BATCH_TRANSFER, WITHDRAW, CREATE_ZERO_NOTE, MERGE_NOTES, PREPARE_WITHDRAW
}
