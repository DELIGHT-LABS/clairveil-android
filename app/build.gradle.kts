plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.clairveil.sample"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.clairveil.sample"
        minSdk = 23
        targetSdk = 36
        versionCode = 1
        versionName = providers.gradleProperty("clairveilVersion").get()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val adapterDir = providers.gradleProperty("clairveilSampleMarooAdapterDir").orNull
    sourceSets.named("main") {
        if (adapterDir == null) {
            java.srcDir("src/standalone/java")
        } else {
            val dir = rootProject.file(adapterDir)
            require(dir.resolve("MarooPrivacyAbi.kt").isFile) { "Expected MarooPrivacyAbi.kt in clairveilSampleMarooAdapterDir" }
            java.srcDirs("src/marooAdapter/java", dir)
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
        unitTests.all { test ->
            val profile = providers.gradleProperty("clairveilSamplePreflight").orNull
            if (profile == null) {
                test.exclude("**/preflight/**")
            } else {
                test.systemProperty("clairveil.sampleProfile", profile)
                test.outputs.upToDateWhen { false }
                test.outputs.doNotCacheIf("Verifies current local services") { true }
                test.reports.junitXml.outputLocation.set(layout.buildDirectory.dir("test-results/localPreflight/${test.name}"))
                test.reports.html.outputLocation.set(layout.buildDirectory.dir("reports/tests/localPreflight/${test.name}"))
            }
        }
    }
}

dependencies {
    implementation(project(":clairveil"))
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("com.google.code.gson:gson:2.11.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}
