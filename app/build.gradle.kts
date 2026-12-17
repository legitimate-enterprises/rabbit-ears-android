plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.ncorti.ktfmt.gradle")
}

android {
    namespace = "enterprises.legitimate.rabbitears"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "enterprises.legitimate.rabbitears"
        minSdk = 26
        targetSdk = 37
        // The commit count of HEAD; a shallow clone builds with a count that is not main's.
        versionCode =
            providers
                .exec { commandLine("git", "rev-list", "--count", "HEAD") }
                .standardOutput
                .asText
                .get()
                .trim()
                .toInt()
        // M.m is the owner's to set, here alone; scripts/cut-release.sh reads it from this line.
        versionName = "1.0.$versionCode"
        val apiVersion =
            providers
                .fileContents(rootProject.layout.projectDirectory.file("openapi.yaml"))
                .asText
                .get()
                .lineSequence()
                .first { it.startsWith("  version:") }
                .substringAfter(":")
                .trim()
        buildConfigField("String", "API_VERSION", "\"$apiVersion\"")
    }

    // Robolectric reads the manifest and resources of the build under test.
    testOptions { unitTests.isIncludeAndroidResources = true }

    // The upload key reaches the build only through scripts/release.sh in the release job;
    // everywhere else the release bundle is unsigned.
    val uploadKeystore = providers.environmentVariable("ANDROID_UPLOAD_KEYSTORE_FILE").orNull
    if (uploadKeystore != null) {
        signingConfigs.create("upload") {
            storeFile = file(uploadKeystore)
            storePassword = providers.environmentVariable("ANDROID_UPLOAD_KEYSTORE_PASSWORD").get()
            keyAlias = "upload"
            // A PKCS12 keystore holds its key under the store's own password.
            keyPassword = storePassword
        }
    }

    buildTypes {
        debug { signingConfig = null }
        // Android Auto's screenshots: a debug build beside the Play install, never replacing it.
        create("screenshots") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".screenshots"
            matchingFallbacks += "debug"
        }
        release {
            signingConfig = signingConfigs.findByName("upload")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        // Upstream releases must not turn a green tree red overnight.
        disable += setOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
    }
}

ktfmt { kotlinLangStyle() }

/** Copies `changelog-android.json` from the repository's root into the app's assets. */
abstract class BundleChangelog : DefaultTask() {
    @get:InputFile abstract val changelog: RegularFileProperty
    @get:OutputDirectory abstract val assets: DirectoryProperty

    @TaskAction
    fun copy() {
        val bundled = assets.file("changelog-android.json").get().asFile
        changelog.get().asFile.copyTo(bundled, overwrite = true)
    }
}

val changelogFile = rootProject.layout.projectDirectory.file("changelog-android.json")
val bundleChangelog =
    tasks.register<BundleChangelog>("bundleChangelog") { changelog = changelogFile }

androidComponents {
    onVariants {
        it.sources.assets?.addGeneratedSourceDirectory(bundleChangelog, BundleChangelog::assets)
    }
}

// println reaches the console under --quiet, so a run that executed nothing
// cannot pass for a green one.
tasks.withType<Test>().configureEach {
    // ChangelogTest decodes the root file.
    inputs.file(changelogFile)
    // The end-to-end classes share one server, which only one may set up.
    maxParallelForks =
        if (System.getenv("RABBIT_EARS_E2E") != null) 1
        else Runtime.getRuntime().availableProcessors()
    afterTest(
        KotlinClosure2<TestDescriptor, TestResult, Unit>(
            { test, result ->
                if (result.resultType == TestResult.ResultType.FAILURE) {
                    println("FAILED ${test.className}.${test.name}")
                    println(result.exception?.stackTraceToString())
                }
            },
        ),
    )
    afterSuite(
        KotlinClosure2<TestDescriptor, TestResult, Unit>(
            { suite, result ->
                if (suite.parent == null) {
                    println(
                        "${result.testCount} tests, ${result.failedTestCount} failed, " +
                            "${result.skippedTestCount} skipped",
                    )
                }
            },
        ),
    )
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    // Casting: the Cast SDK's sessions and channel, the route picker, and media3's Compose cast
    // button and the Player over a Cast session that the video media session publishes.
    implementation("androidx.media3:media3-cast:1.11.1")
    // The device picker the Cast button opens on its first press is an AppCompat dialog.
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.mediarouter:mediarouter:1.8.1")
    implementation("com.google.android.gms:play-services-cast-framework:22.3.1")
    // Reads a picked photo's orientation where ImageDecoder, which applies it, is missing.
    implementation("androidx.exifinterface:exifinterface:1.3.6")
    implementation("androidx.sqlite:sqlite-bundled:2.7.1")
    implementation("androidx.work:work-runtime:2.11.2")
    implementation(project(":api"))
    testImplementation("androidx.sqlite:sqlite-bundled-jvm:2.7.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
