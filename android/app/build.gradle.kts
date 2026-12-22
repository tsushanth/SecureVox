import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

// sherpa-onnx (speaker labels). The AAR is ~50 MB, so it is fetched
// into app/libs on first build instead of being committed, and checked against a
// pinned SHA-256 because it ships native code.
val sherpaVersion = "1.13.8"
val sherpaSha256 = "633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96"
val sherpaAar = layout.projectDirectory.file("libs/sherpa-onnx-$sherpaVersion.aar").asFile

val downloadSherpaOnnx by tasks.registering {
    outputs.file(sherpaAar)
    doLast {
        fun sha256(f: File): String = MessageDigest.getInstance("SHA-256")
            .digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        if (!sherpaAar.exists() || sha256(sherpaAar) != sherpaSha256) {
            sherpaAar.parentFile.mkdirs()
            val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/sherpa-onnx-$sherpaVersion.aar"
            val tmp = File(sherpaAar.parentFile, sherpaAar.name + ".part")
            URI(url).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
            check(sha256(tmp) == sherpaSha256) { "sherpa-onnx AAR checksum mismatch; refusing to use it" }
            tmp.renameTo(sherpaAar)
        }
    }
}
tasks.named("preBuild") { dependsOn(downloadSherpaOnnx) }

android {
    namespace = "com.securevox.app"
    compileSdk = 36
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.securevox.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 56
        versionName = "1.7.11"
        // Exit and check-in questions (feedback/ExitFeedback.kt): the per-app key for the lifecycle server. Blank = nothing is sent.
        // Release: ORG_GRADLE_PROJECT_exitFeedbackKey="$(security find-generic-password -s LIFECYCLE_KEY_SECUREVOX -a app-lifecycle -w)"
        buildConfigField("String", "EXIT_FEEDBACK_KEY", "\"${(project.findProperty("exitFeedbackKey") as String?) ?: ""}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        vectorDrawables {
            useSupportLibrary = true
        }

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }

        // Catalogue switches (see whisper/ModelCatalogue.kt). The compact Hindi model is OFF unless both are given, e.g.
        //   ./gradlew assembleRelease -PcompactHindiEnabled=true -PcompactHindiUrl=https://host.example/ggml-tiny-hi-q5_1.bin
        // The file is hosted by us and downloaded like the other models; nothing here puts a model in the repository or the APK.
        val compactHindiEnabled = providers.gradleProperty("compactHindiEnabled").orElse("false").get().toBoolean()
        val compactHindiUrl = providers.gradleProperty("compactHindiUrl").orElse("").get().replace("\\", "").replace("\"", "")
        // The dot-product native copy is used where the phone provably supports it; -PdotprodEnabled=false ships the baseline only
        // (measured: transcripts differ on 2 to 6 of 40 clips, WER up to +2.2 points for the compact Hindi base model).
        buildConfigField("boolean", "DOTPROD_ENABLED", providers.gradleProperty("dotprodEnabled").orElse("true").get().toBoolean().toString())
        buildConfigField("boolean", "COMPACT_HINDI_ENABLED", compactHindiEnabled.toString())
        buildConfigField("String", "COMPACT_HINDI_URL", "\"$compactHindiUrl\"")

        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DWHISPER_BUILD_TESTS=OFF",
                    "-DWHISPER_BUILD_EXAMPLES=OFF",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
                )
                cppFlags += listOf("-std=c++17", "-O3", "-fPIC")
                arguments += "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384"
            }
        }
    }

    signingConfigs {
        // Credentials come from ~/.gradle/gradle.properties (never from the repo).
        val storeFile = providers.gradleProperty("ANDROID_UPLOAD_STORE_FILE")
        val storePassword = providers.gradleProperty("ANDROID_UPLOAD_STORE_PASSWORD")
        val keyAlias = providers.gradleProperty("ANDROID_UPLOAD_KEY_ALIAS")
        val keyPassword = providers.gradleProperty("ANDROID_UPLOAD_KEY_PASSWORD")
        val signingProps = listOf(storeFile, storePassword, keyAlias, keyPassword)
        if (signingProps.any { it.isPresent } && !signingProps.all { it.isPresent }) {
            logger.warn("Release signing disabled: set all of ANDROID_UPLOAD_STORE_FILE, ANDROID_UPLOAD_STORE_PASSWORD, ANDROID_UPLOAD_KEY_ALIAS, ANDROID_UPLOAD_KEY_PASSWORD")
        }
        if (signingProps.all { it.isPresent }) {
            create("release") {
                this.storeFile = file(storeFile.get())
                this.storePassword = storePassword.get()
                this.keyAlias = keyAlias.get()
                this.keyPassword = keyPassword.get()
            }
        }
    }

    buildTypes {
        // Installs next to the Play build instead of failing on its signature, so a debug
        // install can never touch real recordings.
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }


    // Keep every language in the bundle so the per-app language setting (Android 13+ system picker)
    // can switch to a language other than the phone language without falling back to English.
    bundle {
        language {
            enableSplit = false
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric (tests only): real SQLite for the job table, its race guards and the Room migration.
        unitTests.isIncludeAndroidResources = true
        // Lets the JVM schema-safety test (RoomSafetyNetTest) find app/schemas and the frozen baselines.
        unitTests.all { it.systemProperty("securevox.projectDir", projectDir.path) }
    }

    // Room schema JSON (committed in app/schemas) is also served to instrumented migration tests as assets.
    sourceSets.getByName("androidTest").assets.srcDir("$projectDir/schemas")
}

// Export Room schemas into the repo so every released version has a committed JSON baseline
// (needed by MigrationTestHelper and by the JVM guard in RoomSafetyNetTest). See docs/room-migrations.md.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    // UserSignalKit: the exit and check-in questions (feedback/ExitFeedback.kt)
    implementation(project(":usersignal"))
    // Core Android
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.6.2")
    implementation("androidx.activity:activity-compose:1.8.1")
    implementation("androidx.appcompat:appcompat:1.7.0")

    // Compose
    implementation(platform("androidx.compose:compose-bom:2023.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.7.5")

    // Room Database
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // DataStore for preferences
    implementation("androidx.datastore:datastore-preferences:1.0.0")

    // Media/Audio
    implementation("androidx.media:media:1.7.0")

    // Work Manager for background transcription
    // 2.10 adds the Android 15 foreground-service timeout handling (STOP_REASON_FOREGROUND_SERVICE_TIMEOUT; fixes an ANR when a
    // dataSync worker hits its limit): https://developer.android.com/jetpack/androidx/releases/work
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.biometric:biometric:1.1.0")
    // sherpa-onnx: on-device speaker diarization (AAR fetched by downloadSherpaOnnx)
    implementation(files(sherpaAar))
    // Unpacks the NeMo .tar.bz2 model archive (engines package). Apache 2.0.
    implementation("org.apache.commons:commons-compress:1.27.1")

    // In-App Review
    implementation("com.google.android.play:review:2.0.1")
    implementation("com.google.android.play:review-ktx:2.0.1")

    // RatingKit
    implementation(project(":ratingkit"))
    // "Enjoying SecureVox?" question (RatingKit-Android :enjoy)
    implementation(project(":enjoy"))

    // Testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    // Real SQLite on the JVM, to reproduce the segment foreign-key failure (RecordingGoneTest).
    testImplementation("org.xerial:sqlite-jdbc:3.41.2.2")
    androidTestImplementation("androidx.room:room-testing:2.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2023.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// A release bundle without the exit-feedback key would ship the questions switched off: refuse to build it.
val exitFeedbackKeyForRelease = (project.findProperty("exitFeedbackKey") as String?).orEmpty()
tasks.matching { it.name == "bundleRelease" }.configureEach {
    doFirst {
        if (exitFeedbackKeyForRelease.isBlank()) throw GradleException("exitFeedbackKey is not set (Keychain LIFECYCLE_KEY_SECUREVOX, account app-lifecycle)")
    }
}
