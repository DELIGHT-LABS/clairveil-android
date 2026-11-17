package io.clairveil.sample.ui

import android.view.View
import io.clairveil.sample.presentation.SampleState

internal interface SampleScreen {
    val view: View
    fun render(state: SampleState)
}
