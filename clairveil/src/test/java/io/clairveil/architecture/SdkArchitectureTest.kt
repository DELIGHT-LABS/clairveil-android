package io.clairveil.architecture

import io.clairveil.cosmos.ClairveilCosmosClient
import io.clairveil.evm.ClairveilEvmClient
import io.clairveil.wallet.ClairveilWallet
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SdkArchitectureTest {
    private val sourceRoot = File(requireNotNull(System.getProperty("clairveil.mainSources")))
    private val packageReference = Regex("\\bio\\.clairveil\\.([a-zA-Z][a-zA-Z0-9_]*)")

    @Test
    fun packagesRespectTheFutureArtifactDependencyGraph() {
        val dependencies = mapOf(
            "core" to setOf("core"),
            "query" to setOf("query", "core"),
            "prover" to setOf("prover", "core"),
            "storage" to setOf("storage", "core"),
            "reservation" to setOf("reservation", "storage", "core"),
            "operation" to setOf("operation", "reservation", "storage", "prover", "core"),
            "wallet" to setOf("wallet", "query", "operation", "reservation", "storage", "prover", "core"),
            "cosmos" to setOf("cosmos", "wallet", "query", "operation", "reservation", "storage", "prover", "core"),
            "evm" to setOf("evm", "wallet", "query", "operation", "reservation", "storage", "prover", "core")
        )
        val files = sourceRoot.resolve("io/clairveil").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue("The architecture check must inspect production sources", files.isNotEmpty())
        val violations = files.flatMap { file ->
            val relative = file.relativeTo(sourceRoot.resolve("io/clairveil"))
            val owner = relative.invariantSeparatorsPath.substringBefore('/')
            val allowed = dependencies[owner].orEmpty()
            packageReference.findAll(file.readText()).map { it.groupValues[1] }
                .filter { it !in allowed }.distinct().map { "$relative -> $it" }.toList()
        }
        assertTrue("Forbidden SDK dependencies:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun bothChainAdaptersExposeTheSameExplicitPreparationContract() {
        for (client in listOf(ClairveilCosmosClient::class.java, ClairveilEvmClient::class.java)) {
            assertTrue(client.methods.single { it.name == "wallet" }.returnType == ClairveilWallet::class.java)
        }
    }

    @Test
    fun conformanceFixturesAndLoadersStayOutOfProductionSources() {
        val conformance = sourceRoot.resolve("io/clairveil/conformance")
        assertTrue("Fixture utilities must remain test-only", !conformance.exists() || conformance.walkTopDown().none { it.isFile })
    }

    @Test
    fun runtimeDoesNotShipLegacyPrivacyCodecsRoutesOrMessageTypes() {
        val forbidden = listOf("/clairveil.privacy.v1.Msg", "/v1/prover/", "privacy-fixed-v1", "LegacyNoteCipher", "LegacyTransferBuilder", "LegacyWithdrawBuilder")
        val violations = productionFiles().flatMap { file -> forbidden.filter { it in file.readText() }.map { "${file.name}: $it" } }
        assertTrue(violations.joinToString("\n"), violations.isEmpty())
        assertTrue(productionFiles().none { "/v1/" in it.invariantSeparatorsPath })
    }

    @Test
    fun sourcePathsFollowDeclaredPackages() {
        val violations = productionFiles().mapNotNull { file ->
            val declared = Regex("(?m)^package ([a-zA-Z0-9_.]+)$").find(file.readText())?.groupValues?.get(1)
            val expected = requireNotNull(file.parentFile).relativeTo(sourceRoot).invariantSeparatorsPath.replace('/', '.')
            if (declared == expected) null else "${file.name}: $declared != $expected"
        }
        assertTrue(violations.joinToString("\n"), violations.isEmpty())
    }

    @Test
    fun namedTopLevelTypesHaveSeparateFiles() {
        val type = Regex("(?m)^(?:(?:public|internal|private) )?(?:(?:data|sealed|enum|value|open|abstract) )*(?:class|object|interface) ([A-Za-z0-9_]+)")
        val violations = productionFiles().mapNotNull { file ->
            val names = type.findAll(file.readText()).map { it.groupValues[1] }.toList()
            if (names.size <= 1) null else "${file.name}: $names"
        }
        assertTrue(violations.joinToString("\n"), violations.isEmpty())
    }

    @Test
    fun moduleRootsRemainEntryPointsRatherThanModelBuckets() {
        val roots = mapOf(
            "core" to setOf("ClairveilCore.kt"),
            "cosmos" to setOf("ClairveilCosmosClient.kt", "PrivacyQueryAliases.kt"),
            "evm" to setOf("ClairveilEvmClient.kt")
        )
        val violations = roots.flatMap { (name, allowed) ->
            sourceRoot.resolve("io/clairveil/$name").listFiles().orEmpty()
                .filter { it.extension == "kt" && it.name !in allowed }.map { "$name/${it.name}" }
        }
        assertTrue(violations.joinToString("\n"), violations.isEmpty())
        assertTrue(sourceRoot.resolve("io/clairveil/core/ClairveilCore.kt").readLines().size <= 350)
        assertTrue(sourceRoot.resolve("io/clairveil/wallet/ClairveilWallet.kt").readLines().size <= 250)
    }

    @Test
    fun featureServicesDoNotDependBackOnFacadesOrPlanningPolicy() {
        val violations = productionFiles().filter { it.invariantSeparatorsPath.contains("/core/") && it.name != "ClairveilCore.kt" }
            .filter { "import io.clairveil.core.ClairveilCore" in it.readText() }.map { it.name }.toMutableList()
        val wallet = sourceRoot.resolve("io/clairveil/evm/wallet")
        for (path in listOf("planning", "execution", "query")) {
            wallet.resolve(path).walkTopDown().filter { it.extension == "kt" }.forEach { file ->
                val text = file.readText()
                if ("import io.clairveil.evm.wallet.ClairveilEvmWalletClient" in text) violations += file.name
                if (path == "query" && Regex("import io\\.clairveil\\.evm\\.wallet\\.(execution|planning)\\.").containsMatchIn(text)) violations += file.name
                if (file.name == "EvmWalletActions.kt" && "import io.clairveil.evm.wallet.planning." in text) violations += file.name
                if (path == "planning" && "import io.clairveil.evm.wallet.execution.EvmWalletSpending" in text) violations += file.name
            }
        }
        assertTrue(violations.joinToString("\n"), violations.isEmpty())
    }

    private fun productionFiles(): List<File> = sourceRoot.resolve("io/clairveil").walkTopDown().filter { it.extension == "kt" }.toList()
}
