package io.clairveil.sample

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.note.v2.V2NoteCipher

class MainActivity : Activity() {
    private val output: TextView by lazy { TextView(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val runButton = Button(this).apply {
            text = "Run SDK sample"
            setOnClickListener { output.text = runSampleFlow() }
        }

        output.apply {
            textSize = 14f
            setTextIsSelectable(true)
            text = runSampleFlow()
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(32, 48, 32, 32)
            addView(
                runButton,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                output,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 24 }
            )
        }

        setContentView(
            ScrollView(this).apply { addView(content) }
        )
    }

    private fun runSampleFlow(): String {
        val core = ClairveilCore()
        return RootSeed.fromBytes(ByteArray(32) { it.toByte() }).use { seed ->
            core.derivePrivacyMaterial(seed, "clairs", "sample-local").use { material ->
                describeSampleNote(core, material)
            }
        }
    }

    private fun describeSampleNote(core: ClairveilCore, material: PrivacyMaterial): String {
        val note = core.createNote(
            assetId = AssetId("uclair"),
            amount = BaseUnits.of(1_000_000),
            recipient = material.shieldedAddress,
            memo = "sample deposit"
        )
        val commitment = core.noteCommitment(note)
        val cipher = V2NoteCipher()
        val encrypted = cipher.encryptDeposit(note, material).envelope
        val decrypted = cipher.decrypt(encrypted, material)
        val nullifier = core.nullifier(note)

        return buildString {
            appendLine("Clairveil Android SDK sample")
            appendLine()
            appendLine("Shielded address")
            appendLine(material.shieldedAddress.encoded)
            appendLine()
            appendLine("Note commitment")
            appendLine(commitment.toHex(prefix = true))
            appendLine()
            appendLine("Nullifier")
            appendLine(nullifier.toHex(prefix = true))
            appendLine()
            appendLine("Encrypted note bytes")
            appendLine(encrypted.toByteArray().size)
            appendLine()
            appendLine("Decrypt round-trip")
            appendLine(if (decrypted?.let(core::noteCommitment) == commitment) "OK" else "FAILED")
        }
    }
}
