package io.clairveil.cosmos.query

internal fun Long?.orZero(): Long = this ?: 0L
