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
