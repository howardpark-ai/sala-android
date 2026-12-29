import com.android.build.api.dsl.ApplicationBuildType
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// The signing key is made once by scripts/ensure-keystore.sh and kept on the build machine, outside any repository.
// The password is read from its file here and is never printed or passed on a command line.
val signingDir = file(
    System.getenv("CALLTEST_SIGNING_DIR")
        ?: "${System.getProperty("user.home")}/.android-signing/call-test",
)
val keystoreFile = signingDir.resolve("call-test.p12")
val passwordFile = signingDir.resolve("password")
val canSign = keystoreFile.isFile && passwordFile.isFile

// The Google web client id (serverClientId of the native sign-in) is not committed: it is read from one line of a file next to the signing key on the
// build machine. A missing or malformed file gives an empty id, so CI and the unit tests still build; the app then says the sign-in is not set up.
// It is never printed.
val webClientId: String = signingDir.resolve("web-client-id").takeIf { it.isFile }
    ?.readLines()?.firstOrNull()?.trim()?.takeIf { Regex("[A-Za-z0-9._-]+").matches(it) }
    ?: ""

// The server this build talks to is not committed either. The release build reads `domain` and `boards` (three board names, comma separated) from
// deployment.properties next to the signing key, and fails without them. The debug build and the unit tests always use the examples below.
class Deployment(val domain: String, val boards: List<String>)

val exampleDeployment = Deployment("example.test", listOf("alpha", "beta-dev", "gamma-team"))
val deploymentFile = signingDir.resolve("deployment.properties")
val releaseDeployment: Deployment? = deploymentFile.takeIf { it.isFile }?.let { file ->
    val properties = Properties().apply { file.inputStream().use { load(it) } }
    val domain = properties.getProperty("domain", "").trim()
    val boards = properties.getProperty("boards", "").split(",").map { it.trim() }
    val wellFormed = Regex("[a-z0-9-]+([.][a-z0-9-]+)+").matches(domain) &&
        boards.size == 3 && boards.all { Regex("[a-z0-9][a-z0-9-]*").matches(it) }
    require(wellFormed) { "$file: needs domain=<host name> and boards=<three board names, comma separated>" }
    Deployment(domain, boards)
}

// the board's browser host and the app's own host are each named once, in Hosts.kt: the manifest's link filters take them from those lines
fun hostLabel(name: String): String {
    val hosts = fileTree("src/main/kotlin").matching { include("**/screen/Hosts.kt") }.singleFile
    val line = Regex("""const val $name = "([a-z0-9-]+)[.]\$\{BuildConfig[.]DOMAIN\}"""")
    return requireNotNull(line.find(hosts.readText())) { "$hosts: no $name line" }.groupValues[1]
}

val boardHostLabel = hostLabel("BOARD_HOST")
val appHostLabel = hostLabel("APP_HOST")

fun ApplicationBuildType.deployment(value: Deployment) {
    buildConfigField("String", "DOMAIN", "\"${value.domain}\"")
    buildConfigField("String", "BOARDS", "\"${value.boards.joinToString("|")}\"")
    manifestPlaceholders["boardHost"] = "$boardHostLabel.${value.domain}"
    manifestPlaceholders["appHost"] = "$appHostLabel.${value.domain}"
    value.boards.forEachIndexed { index, board -> manifestPlaceholders["board${index + 1}"] = board }
}

android {
    namespace = "ai.salamander.app"
    compileSdk {
        version = release(37)
    }
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "hp.ops.calltest"
        minSdk = 29
        targetSdk = 36
        versionCode = 31
        versionName = "0.5.19"
        buildConfigField("String", "WEB_CLIENT_ID", "\"$webClientId\"")
    }

    signingConfigs {
        if (canSign) {
            create("release") {
                storeFile = keystoreFile
                storeType = "PKCS12"
                storePassword = passwordFile.readText().trim()
                keyAlias = "calltest"
                keyPassword = passwordFile.readText().trim()
            }
        }
    }

    buildTypes {
        debug {
            deployment(exampleDeployment)
        }
        release {
            deployment(releaseDeployment ?: exampleDeployment)
            isMinifyEnabled = false
            if (canSign) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    // errors and warnings fail; a finding already in the baseline does not
    lint {
        abortOnError = true
        warningsAsErrors = true
        // "a newer version is out": the answer changes on its own, with no change here
        disable += setOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
        baseline = rootProject.file("config/lint-baseline.xml")
    }

    // the dependency list the Play store reads; this app never goes there
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

// a release APK that talks to the example server must never be built
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    val missing = releaseDeployment == null
    val expected = deploymentFile.path
    doFirst { require(!missing) { "the release build needs $expected (domain and boards)" } }
}

// the unit tests' temporary files stay inside the build folder, which scripts/build.sh keeps locked and removes
tasks.withType<Test>().configureEach {
    val temporary = layout.buildDirectory.dir("test-tmp").get().asFile
    doFirst { temporary.mkdirs() }
    systemProperty("java.io.tmpdir", temporary.path)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.telecom)
    // the page's photo input opens Android's photo picker through its contract (PickVisualMedia, since 1.6; an older copy comes in with the sign-in libraries)
    implementation(libs.androidx.activity)
    implementation(libs.coroutines.android)
    // the sala web screen: Credential Manager "Sign in with Google" (native account chooser, a Google ID token) and the page bridge (addWebMessageListener)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.browser)
    // sala's notifications: Web Push for an Android app (the connector), carried by Google's push service with no Firebase project (the embedded distributor)
    implementation(libs.unifiedpush.connector)
    implementation(libs.unifiedpush.embedded.fcm)
    testImplementation(libs.junit)
    // on the phone org.json is Android's own; the JVM tests need a real one
    testImplementation(libs.json)
    // the connector brings it at run time only; the test that opens a push message names its types (keep it at the connector's version)
    testImplementation(libs.tink)
}
