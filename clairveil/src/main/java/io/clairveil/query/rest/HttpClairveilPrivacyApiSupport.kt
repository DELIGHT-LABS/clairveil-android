package io.clairveil.query.rest

internal fun Long?.orZero(): Long = this ?: 0L
