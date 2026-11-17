package io.clairveil.sample.data

import com.google.gson.Gson
import com.google.gson.GsonBuilder

internal object SampleJson {
    val gson: Gson = GsonBuilder().disableHtmlEscaping().create()
}
