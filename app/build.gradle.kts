import java.util.Base64
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// CI writes app/keystore.properties from repository secrets (see .github/workflows/build.yml).
val keystoreProps = Properties().apply {
    val f = file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasReleaseKey = keystoreProps.getProperty("keyBase64") != null

android {
    namespace = "app.lumilipdf"
    // Compose 1.13 / backdrop 2.0.2 need the 37.2 platform (Android 17 QPR2).
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "app.lumilipdf"
        // 35 = Android 15: PdfRenderer gained text search (Page.searchText) there.
        minSdk = 35
        targetSdk = 37
        versionCode = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull() ?: 1
        // built on this computer (tools outside the repo set LOCAL_BUILD): "0.4.0-l3", the update
        // check reads only what is before the '-'
        versionName = "0.5.0" + (providers.environmentVariable("LOCAL_BUILD").orNull?.let { "-l$it" } ?: "")
    }

    signingConfigs {
        create("release") {
            if (hasReleaseKey) {
                val ks = layout.buildDirectory.file("signing/release.p12").get().asFile
                ks.parentFile.mkdirs()
                ks.writeBytes(Base64.getDecoder().decode(keystoreProps.getProperty("keyBase64").trim()))
                storeFile = ks
                storeType = "pkcs12"
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    // Text recognition (ML Kit, Chinese + Latin): "play" asks Google Play services for the model
    // (downloaded once, nothing in the APK); "full" bundles it, for phones without Play services.
    flavorDimensions += "ocr"
    productFlavors {
        create("play") { dimension = "ocr" }
        create("full") {
            dimension = "ocr"
            versionNameSuffix = "-full"
            ndk { abiFilters += "arm64-v8a" }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (hasReleaseKey) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "DebugProbesKt.bin", "kotlin-tooling-metadata.json")
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    // Liquid-glass backdrop (live blur + lens refraction via RuntimeShader), Apache-2.0.
    implementation("io.github.kyant0:backdrop:2.0.2")
    implementation("io.github.kyant0:shapes:1.2.1")
    "playImplementation"("com.google.android.gms:play-services-mlkit-text-recognition-chinese:16.0.2")
    "fullImplementation"("com.google.mlkit:text-recognition-chinese:16.0.1")
}
