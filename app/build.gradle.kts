plugins {
    id("com.android.application")
}

android {
    namespace = "io.clairveil.sample"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.clairveil.sample"
        minSdk = 23
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":clairveil"))
    testImplementation("junit:junit:4.13.2")
}
