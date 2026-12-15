import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Machine-local values (never committed): local.properties, or the environment on a build server.
//   MAPS_API_KEY=…                  Google Maps SDK + Places + Routes; without it Klar uses the phone's
//                                   geocoder and straight-line distances, and shows no map tiles
//   KLAR_KEYSTORE=/path/upload.jks  release signing; without it the release build is signed with
//   KLAR_KEYSTORE_PASSWORD=…        the debug key (fine for checking R8, not for uploading)
//   KLAR_KEY_ALIAS=…
//   KLAR_KEY_PASSWORD=…
val local = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun secret(name: String): String? = (local.getProperty(name) ?: System.getenv(name))?.takeIf { it.isNotBlank() }

// The version people see is the iPhone app's (project.yml's MARKETING_VERSION), so both stores match.
val marketingVersion: String = rootProject.file("../project.yml").takeIf { it.exists() }?.readText()
    ?.let { Regex("""MARKETING_VERSION:\s*"?([0-9.]+)"?""").find(it)?.groupValues?.get(1) }
    ?: "1.0"

android {
    namespace = "dk.koster.klar"
    compileSdk = 37

    defaultConfig {
        applicationId = "dk.koster.klar"
        minSdk = 26
        targetSdk = 37
        // Play's own build number; raise by one for every upload.
        versionCode = 1
        versionName = marketingVersion

        val mapsKey = secret("MAPS_API_KEY") ?: ""
        buildConfigField("String", "MAPS_API_KEY", "\"$mapsKey\"")
        manifestPlaceholders["MAPS_API_KEY"] = mapsKey
    }

    signingConfigs {
        val keystore = secret("KLAR_KEYSTORE")
        if (keystore != null) {
            create("upload") {
                storeFile = file(keystore)
                storePassword = secret("KLAR_KEYSTORE_PASSWORD")
                keyAlias = secret("KLAR_KEY_ALIAS")
                keyPassword = secret("KLAR_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("upload") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        // Android 13+ lists Klar's languages under Settings › Apps › Klar › Language.
        generateLocaleConfig = true
    }

    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.okhttp)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime)
    implementation(libs.billing)
    implementation(libs.maps.compose)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
