// The Android Gradle plugin 9 compiles Kotlin itself; the line below only pins which Kotlin compiler it uses.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath(libs.kotlin.gradle.plugin)
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
}

// scripts/build.sh passes -PbuildRoot=<temp folder> so that no build output lands in the source tree (copying the output back from the test machine would carry it too).
val buildRoot = providers.gradleProperty("buildRoot").orNull
if (buildRoot != null) {
    allprojects {
        layout.buildDirectory.set(file("$buildRoot/${project.name}"))
    }
}

// detekt and ktlint run from their command lines, so neither needs a Gradle plugin. Android Lint is
// set up in app/build.gradle.kts. detekt and Android Lint fail only on a finding that is not in
// their baseline under config/. ktlint has no baseline, since its own matches by line number: the
// ktlint task reports the whole tree, and scripts/ktlint-added-lines.sh keeps the added lines.

// Each tool's run-time libraries. The root project has no Java plugin, so every attribute that
// tells a library's jar from its sources jar or its compile-time variant is asked for here.
fun toolClasspath(name: String) = configurations.create(name) {
    attributes {
        val jvm = TargetJvmEnvironment.STANDARD_JVM
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(jvm))
    }
}
val detektTool = toolClasspath("detektTool")
val ktlintTool = toolClasspath("ktlintTool")

dependencies {
    detektTool(libs.detekt.cli)
    ktlintTool(libs.ktlint.cli)
}

// -PnewBaselines writes the detekt baseline again from what is in the tree. For Android Lint,
// delete config/lint-baseline.xml and run :app:lintDebug.
val newBaselines = providers.gradleProperty("newBaselines").isPresent

tasks.register<JavaExec>("detekt") {
    group = "verification"
    classpath = detektTool
    mainClass = "io.gitlab.arturbosch.detekt.cli.Main"
    args("--input", "app/src", "--base-path", ".")
    args("--build-upon-default-config", "--config", "config/detekt.yml")
    args("--baseline", "config/detekt-baseline.xml")
    if (newBaselines) args("--create-baseline")
}

tasks.register<JavaExec>("ktlint") {
    group = "verification"
    classpath = ktlintTool
    mainClass = "com.pinterest.ktlint.Main"
    args("--relative", "--reporter=checkstyle,output=build/reports/ktlint.xml")
    args("app/src/**/*.kt", "*.kts", "app/*.kts")
}
