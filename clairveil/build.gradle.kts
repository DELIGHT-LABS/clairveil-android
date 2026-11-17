plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    `maven-publish`
}

group = "io.clairveil"
version = "0.1.0-alpha01"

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
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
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
    description = "Builds the pinned public-data Groth16 JNI verifier for all four Android ABIs."
    inputs.files(verifierSources, verifierBuildScript)
    inputs.property("goVersion", goVersion)
    inputs.property("ndkVersion", android.ndkVersion.orEmpty())
    outputs.dir(verifierJni)
    environment("ANDROID_NDK_HOME", android.sdkDirectory.resolve("ndk/${android.ndkVersion}").absolutePath)
    commandLine("bash", verifierBuildScript.asFile.absolutePath, "android", verifierJni.get().asFile.absolutePath)
}

val buildAuditVerifierHost = tasks.register<Exec>("buildAuditVerifierHost") {
    group = "verification"
    description = "Builds the same JNI verifier for real-proof JVM tests on the build host."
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
    inputs.property("goVersion", goVersion)
    outputs.dir(nativeNotices)
    commandLine("bash", script.asFile.absolutePath, nativeNotices.get().asFile.absolutePath)
}

abstract class PrepareRealProofAssets : DefaultTask() {
    @get:InputFile
    abstract val fixture: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        val directory = outputDirectory.get().asFile
        check(directory.isDirectory || directory.mkdirs())
        fixture.get().asFile.copyTo(directory.resolve(fixture.get().asFile.name), overwrite = true)
    }
}

val copyRealProofTestAssets = tasks.register<PrepareRealProofAssets>("copyRealProofTestAssets") {
    fixture.set(layout.projectDirectory.file("src/test/resources/conformance/privacy_groth16_v2_go_v0_6_1.json"))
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
    if (name == "releaseSourcesJar") {
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        eachFile { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
        from(verifierModule) {
            exclude("**/*_test.go")
            into("native/auditverifier")
        }
    }
}

publishing {
    publications {
        create<MavenPublication>("release") {
            groupId = "io.clairveil"
            artifactId = "clairveil-android"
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
