import com.android.build.api.artifact.SingleArtifact
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    `maven-publish`
}

val onJitPack = providers.environmentVariable("JITPACK").orNull == "true"
group = if (onJitPack) providers.environmentVariable("GROUP").get() else "io.clairveil"
version = if (onJitPack) providers.environmentVariable("VERSION").get() else providers.gradleProperty("clairveilVersion").get()

android {
    namespace = "io.clairveil"
    compileSdk = 36
    ndkVersion = "27.0.12077973"

    defaultConfig {
        minSdk = 23
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    kotlinOptions {
        jvmTarget = "11"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            if (!providers.gradleProperty("clairveilLiveE2e").isPresent) {
                it.exclude("**/e2e/**")
            } else {
                it.outputs.upToDateWhen { false }
                it.reports.junitXml.outputLocation.set(layout.buildDirectory.dir("test-results/cosmosV2LiveE2e/${it.name}"))
                it.reports.html.outputLocation.set(layout.buildDirectory.dir("reports/tests/cosmosV2LiveE2e/${it.name}"))
            }
            val sources = layout.projectDirectory.dir("src/main/java").asFile
            it.systemProperty("clairveil.mainSources", sources.absolutePath)
            it.inputs.dir(sources).withPropertyName("sdkArchitectureSources")
        }
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.test:runner:1.6.1")
    androidTestImplementation("junit:junit:4.13.2")
}

val verifierModule = layout.projectDirectory.dir("native/auditverifier")
val verifierSources = fileTree(verifierModule) { exclude("**/*_test.go") }
val verifierBuildScript = rootProject.layout.projectDirectory.file("tools/build-audit-verifier.sh")
val verifierJni = layout.buildDirectory.dir("generated/auditVerifierJni")
val verifierHost = layout.buildDirectory.dir("native-audit/host")
val nativeNotices = layout.buildDirectory.dir("generated/nativeNotices")
val goCommand = providers.environmentVariable("CLAIRVEIL_GO").orElse("go")
val goVersion = providers.exec { commandLine(goCommand.get(), "version") }.standardOutput.asText

val buildAuditVerifierAndroid = tasks.register<Exec>("buildAuditVerifierAndroid") {
    group = "build"
    description = "Builds the pinned Groth16 JNI prover and verifier for all four Android ABIs."
    inputs.files(verifierSources, verifierBuildScript)
    inputs.property("goVersion", goVersion)
    inputs.property("ndkVersion", android.ndkVersion.orEmpty())
    outputs.dir(verifierJni)
    environment("ANDROID_NDK_HOME", android.sdkDirectory.resolve("ndk/${android.ndkVersion}").absolutePath)
    commandLine("bash", verifierBuildScript.asFile.absolutePath, "android", verifierJni.get().asFile.absolutePath)
}

val buildAuditVerifierHost = tasks.register<Exec>("buildAuditVerifierHost") {
    group = "verification"
    description = "Builds the native prover and verifier for real-proof JVM tests on the build host."
    inputs.files(verifierSources, verifierBuildScript)
    inputs.property("goVersion", goVersion)
    inputs.property("host", "${System.getProperty("os.name")}/${System.getProperty("os.arch")}")
    inputs.property("javaHome", System.getProperty("java.home"))
    outputs.dir(verifierHost)
    environment("JAVA_HOME", System.getProperty("java.home"))
    commandLine("bash", verifierBuildScript.asFile.absolutePath, "host", verifierHost.get().asFile.absolutePath)
}

val verifyAuditVerifierBinaries = tasks.register<Exec>("verifyAuditVerifierBinaries") {
    group = "verification"
    description = "Checks every shipped ABI for the JNI export and 16 KB ELF segment alignment."
    dependsOn(buildAuditVerifierAndroid)
    val script = rootProject.layout.projectDirectory.file("tools/check-audit-verifier-binaries.sh")
    inputs.dir(verifierJni)
    inputs.file(script)
    environment("ANDROID_NDK_HOME", android.sdkDirectory.resolve("ndk/${android.ndkVersion}").absolutePath)
    commandLine("bash", script.asFile.absolutePath, verifierJni.get().asFile.absolutePath)
}

val generateNativeNotices = tasks.register<Exec>("generateNativeNotices") {
    inputs.files(verifierModule.file("go.mod"), verifierModule.file("go.sum"), verifierModule.file("NOTICE.md"))
    val script = rootProject.layout.projectDirectory.file("tools/generate-native-notices.sh")
    inputs.file(script)
    inputs.files(rootProject.file("LICENSE"), rootProject.file("NOTICE"))
    inputs.property("goVersion", goVersion)
    outputs.dir(nativeNotices)
    commandLine("bash", script.asFile.absolutePath, nativeNotices.get().asFile.absolutePath)
}

abstract class PrepareRealProofAssets : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val fixtures: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        val directory = outputDirectory.get().asFile
        check(directory.isDirectory || directory.mkdirs())
        fixtures.forEach { it.copyTo(directory.resolve(it.name), overwrite = true) }
    }
}

val copyRealProofTestAssets = tasks.register<PrepareRealProofAssets>("copyRealProofTestAssets") {
    fixtures.from(listOf("privacy_groth16_v2_go_v0_6_1.json", "privacy_runtime_v2_go_v0_6_1.json").map { layout.projectDirectory.file("src/test/resources/conformance/$it") })
    outputDirectory.set(layout.buildDirectory.dir("generated/realProofTestAssets"))
}

android.sourceSets.getByName("main").jniLibs.srcDir(verifierJni)
android.sourceSets.getByName("main").resources.srcDir(nativeNotices)
android.sourceSets.getByName("test").java.srcDir("src/sharedTest/java")
android.sourceSets.getByName("androidTest").java.srcDir("src/sharedTest/java")
androidComponents.onVariants { variant ->
    variant.androidTest?.sources?.assets?.addGeneratedSourceDirectory(copyRealProofTestAssets, PrepareRealProofAssets::outputDirectory)
}
tasks.named("preBuild") { dependsOn(buildAuditVerifierAndroid, generateNativeNotices) }
tasks.withType<Test>().configureEach {
    dependsOn(buildAuditVerifierHost)
    inputs.dir(verifierHost).withPropertyName("nativeAuditVerifierLibrary")
    jvmArgs("-Djava.library.path=${verifierHost.get().asFile.absolutePath}")
}
tasks.withType<Zip>().configureEach {
    if (name == "sourceReleaseJar") {
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        eachFile { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
        from(rootProject.files("LICENSE", "NOTICE")) { into("META-INF") }
        from(verifierModule) {
            exclude("**/*_test.go")
            into("native/auditverifier")
        }
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val aar = variant.artifacts.get(SingleArtifact.AAR)
    tasks.register<Exec>("verifyChainNeutralAar") {
        group = "verification"
        description = "Reject chain-owned ABI code, wallet classes and deployment markers in the published AAR."
        val checker = rootProject.layout.projectDirectory.file("tools/CheckChainNeutralAar.java")
        inputs.files(aar, checker)
        commandLine("${System.getProperty("java.home")}/bin/java", checker.asFile, aar.get().asFile)
    }
    tasks.register("verifyReleaseNotices") {
        group = "verification"
        description = "Checks that the distributed AAR and source JAR retain the upstream attribution."
        val sources = tasks.named<Zip>("sourceReleaseJar").flatMap { it.archiveFile }
        val notice = rootProject.layout.projectDirectory.file("NOTICE")
        inputs.files(aar, sources, notice)
        doLast {
            val expected = notice.asFile.readBytes()
            ZipFile(sources.get().asFile).use { jar ->
                val entry = checkNotNull(jar.getEntry("META-INF/NOTICE")) { "Missing NOTICE in sources" }
                check(jar.getInputStream(entry).use { it.readBytes() }.contentEquals(expected)) { "Incorrect source NOTICE" }
                checkNotNull(jar.getEntry("native/auditverifier/cmd/jni/bridge.c")) { "Missing native sources" }
            }
            ZipFile(aar.get().asFile).use { archive ->
                val classes = checkNotNull(archive.getEntry("classes.jar")) { "Missing classes.jar" }
                ZipInputStream(archive.getInputStream(classes)).use { jar ->
                    checkNotNull(generateSequence { jar.nextEntry }.firstOrNull { it.name == "META-INF/clairveil-native/CLAIRVEIL_NOTICE" }) {
                        "Missing upstream NOTICE in AAR"
                    }
                    check(jar.readBytes().contentEquals(expected)) { "Incorrect AAR NOTICE" }
                }
            }
        }
    }
}

tasks.withType<org.gradle.api.publish.maven.tasks.AbstractPublishToMaven>().configureEach {
    dependsOn("verifyReleaseNotices", "verifyChainNeutralAar")
}

publishing {
    publications {
        create<MavenPublication>("release") {
            groupId = project.group.toString()
            artifactId = if (onJitPack) providers.environmentVariable("ARTIFACT").get() else rootProject.name
            version = project.version.toString()

            afterEvaluate {
                from(components["release"])
            }

            pom {
                name.set("Clairveil Android")
                description.set("Android SDK for Clairveil privacy features")
                url.set("https://github.com/DELIGHT-LABS/clairveil-android")
                licenses {
                    license {
                        name.set("Apache License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    }
                }
                developers {
                    developer {
                        id.set("delight-labs")
                        name.set("DELIGHT LABS")
                    }
                }
                scm {
                    url.set("https://github.com/DELIGHT-LABS/clairveil-android")
                }
            }
        }
    }
}

// Compile the future shared/Cosmos/EVM artifacts independently, without changing today's AAR.
val boundaryCompiler by configurations.creating
dependencies { boundaryCompiler("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.0.21") }

fun registerBoundaryCompilation(name: String, chain: String?) = tasks.register<JavaExec>(name) {
    classpath = boundaryCompiler
    mainClass.set("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler")
    val sources = fileTree("src/main/java") {
        if (chain == null) {
            exclude("io/clairveil/cosmos/**", "io/clairveil/evm/**")
        } else {
            include("io/clairveil/$chain/**")
        }
    }
    val output = layout.buildDirectory.dir("sdk-boundaries/${chain ?: "shared"}")
    val sharedOutput = layout.buildDirectory.dir("sdk-boundaries/shared")
    if (chain != null) {
        dependsOn("compileSharedBoundary")
        inputs.dir(sharedOutput).withPropertyName("sharedSdkClasses")
    }
    inputs.files(sources)
    inputs.files(provider { configurations.getByName("debugCompileClasspath") }).withPropertyName("boundaryLibraries")
    inputs.files(provider { android.bootClasspath }).withPropertyName("androidApi")
    outputs.dir(output)
    doFirst {
        delete(output)
        val libraries = files(configurations.getByName("debugCompileClasspath"), android.bootClasspath)
        val compileClasspath = if (chain == null) libraries else libraries + files(sharedOutput)
        setArgs(
            listOf(
                "-jvm-target", "11", "-no-stdlib", "-no-reflect",
                "-module-name", "clairveil-${chain ?: "shared"}-boundary",
                "-classpath", compileClasspath.asPath,
                "-d", output.get().asFile.absolutePath
            ) + sources.files.sortedBy { it.path }.map { it.absolutePath }
        )
    }
}

val compileSharedBoundary = registerBoundaryCompilation("compileSharedBoundary", null)
val chainBoundaryTasks = listOf("cosmos", "evm").map { chain ->
    registerBoundaryCompilation("compile${chain.replaceFirstChar(Char::uppercaseChar)}Boundary", chain)
}

val verifySdkBoundaries = tasks.register("verifySdkBoundaries") {
    group = "verification"
    description = "Verifies that either chain adapter compiles with only the shared SDK and its own sources."
    dependsOn(chainBoundaryTasks)
}

tasks.named("check") { dependsOn(verifySdkBoundaries, verifyAuditVerifierBinaries, "verifyChainNeutralAar") }
