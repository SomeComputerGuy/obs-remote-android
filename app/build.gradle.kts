plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val obsrVersion = (project.findProperty("obsr.version") as String?)?.trim()
    ?.takeIf { it.isNotEmpty() } ?: "0.1.0"
require(obsrVersion.matches(Regex("""\d+\.\d+\.\d+"""))) {
    "obsr.version must be X.Y.Z (got '$obsrVersion')"
}
val versionParts = obsrVersion.split(".").map { it.toIntOrNull() }
require(versionParts.all { it != null }) {
    "obsr.version components out of range (got '$obsrVersion')"
}
val (vMajor, vMinor, vPatch) = versionParts.map { it!! }
require(vMinor in 0..99 && vPatch in 0..99 && vMajor in 0..209999) {
    "obsr.version minor/patch must be 0..99 and versionCode < 2100000000 (got '$obsrVersion')"
}
val obsrVersionCode = vMajor * 10000 + vMinor * 100 + vPatch
require(obsrVersionCode >= 1) { "obsr.version must be > 0.0.0 so versionCode >= 1 (got '$obsrVersion')" }

android {
    namespace = "io.github.somecomputerguy.obsremote"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.somecomputerguy.obsremote"
        minSdk = 26
        targetSdk = 35
        versionCode = obsrVersionCode
        versionName = obsrVersion
    }

    signingConfigs {
        create("release") {
            val storeFilePath = System.getenv("OBSR_KEYSTORE")?.takeIf { it.isNotEmpty() }
            val storePass = System.getenv("OBSR_KEYSTORE_PASSWORD")?.takeIf { it.isNotEmpty() }
            val keyAliasName = System.getenv("OBSR_KEY_ALIAS")?.takeIf { it.isNotEmpty() }
            val keyPass = System.getenv("OBSR_KEY_PASSWORD")?.takeIf { it.isNotEmpty() }
            if (storeFilePath != null && storePass != null && keyAliasName != null && keyPass != null) {
                storeFile = file(storeFilePath)
                storePassword = storePass
                keyAlias = keyAliasName
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (signingConfigs.getByName("release").storeFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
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
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "/META-INF/DEPENDENCIES",
        )
    }
}

dependencies {
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.json)
}
