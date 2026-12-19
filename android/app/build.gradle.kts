plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Kav Beta (builds from beta/ branches; locally KAV_BETA=true). See beta/README.md.
val kavBeta = System.getenv("KAV_BETA") == "true"

android {
    namespace = "uk.noammm.kav"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        targetSdk = 35
        // CI builds count up from 1000 so every build installs as an update.
        val ci = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        versionCode = if (ci != null) 1000 + ci else 19
        // Builds from beta/ branches are beta builds of Kav itself (same app, same data): they carry the
        // experiments, remote switches and log, active while Settings → "Beta channel" is on.
        // Locally: KAV_BETA=true tools/android_build.sh …
        val beta = kavBeta
        versionName = if (ci != null) (if (beta) "2.0-beta.$ci" else "2.0-gigi.$ci") else if (beta) "2.0-beta" else "2.0"
        applicationId = "uk.noammm.kav"
        resValue("string", "app_name", "Kav")
        buildConfigField("boolean", "BETA", beta.toString())
        // Which branch the beta follows for its switches (flags.json).
        buildConfigField("String", "BETA_BRANCH", "\"" + (System.getenv("GITHUB_REF_NAME") ?: "beta/dev") + "\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // MapLibre's renderer is native code. Every phone Kav can reach is arm64;
        // x86_64 stays so the release APK still installs on the emulator.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    // A fixed key in the repo, so every CI build installs over the last one.
    val kavKey = rootProject.file("../signing/debug.keystore")
    signingConfigs {
        create("kav") {
            storeFile = kavKey
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Signed with the local debug key: there is no store listing, and an update
            // only installs over the previous one if both carry the same signature.
            signingConfig = signingConfigs.getByName(if (kavKey.exists()) "kav" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }

    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.maplibre.gl:android-sdk:12.3.1")
    // Google's fused location, beside Kav's own (DualGps).
    implementation("com.google.android.gms:play-services-location:21.3.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    androidTestImplementation("androidx.test:runner:1.6.2")
    // Plain JVM tests for the trip maths that can't be checked by eye (app/src/test).
    testImplementation("junit:junit:4.13.2")
    // Android only stubs org.json for plain JVM tests; this is the real one, for the feed readers.
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
