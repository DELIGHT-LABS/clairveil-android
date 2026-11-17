package io.clairveil.cosmos.transaction

import io.clairveil.core.amount.BaseUnits

internal fun BaseUnits.toCosmosCoin(denom: String): String = "${value}$denom"
