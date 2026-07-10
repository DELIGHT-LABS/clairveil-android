plugins {
    id("com.android.application") version "8.13.1" apply false
    id("com.android.library") version "8.13.1" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jlleitschuh.gradle.ktlint") version "11.5.1"
}

subprojects {
    apply(plugin = "org.jlleitschuh.gradle.ktlint")

    val ktlintClasspath = configurations.named("ktlint")

    tasks.register<JavaExec>("ktlintSourceCheck") {
        group = "verification"
        description = "Runs ktlint on Kotlin source files."
        classpath = ktlintClasspath.get()
        mainClass.set("com.pinterest.ktlint.Main")
        jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
        args("--android", "src/**/*.kt")
    }

    tasks.register<JavaExec>("ktlintSourceFormat") {
        group = "formatting"
        description = "Runs ktlint formatter on Kotlin source files."
        classpath = ktlintClasspath.get()
        mainClass.set("com.pinterest.ktlint.Main")
        jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
        args("-F", "--android", "src/**/*.kt")
    }

    tasks.named("ktlintCheck") {
        dependsOn("ktlintSourceCheck")
    }

    tasks.named("ktlintFormat") {
        dependsOn("ktlintSourceFormat")
    }
}
