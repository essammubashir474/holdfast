import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The key is not in the repository. Without signing/signing.properties the APK comes out unsigned.
val signingFile = rootProject.file("signing/signing.properties")
val signingProps = Properties().apply {
    if (signingFile.exists()) signingFile.inputStream().use { load(it) }
}

android {
    namespace = "com.essam.holdfast"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.essam.holdfast"
        minSdk = 30
        targetSdk = 35
        versionCode = 10
        versionName = "0.9.1"
    }

    signingConfigs {
        if (signingFile.exists()) {
            create("holdfast") {
                storeFile = rootProject.file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        // Same key for both, so a test build can replace a release without losing the setup.
        debug {
            signingConfig = signingConfigs.findByName("holdfast") ?: signingConfig
        }
        release {
            signingConfig = signingConfigs.findByName("holdfast")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // The release with the hook for the test scripts: what they pass on is what gets published.
        create("rehearsal") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
        }
    }

    sourceSets.getByName("rehearsal") {
        kotlin.srcDir("src/debug/kotlin")
        manifest.srcFile("src/debug/AndroidManifest.xml")
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf("META-INF/*.version", "META-INF/**/LICENSE*", "kotlin/**", "DebugProbesKt.bin")
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":core"))
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.2")

    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
}
