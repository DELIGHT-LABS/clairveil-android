plugins {
    id("com.android.library")
    `maven-publish`
}

group = "io.clairveil"
version = "0.1.0-alpha01"

android {
    namespace = "io.clairveil"
    compileSdk = 36

    defaultConfig {
        minSdk = 23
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
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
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
