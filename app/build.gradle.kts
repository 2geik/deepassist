import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// .env stays outside Git. Its values are embedded in debug APKs only.
val envProperties = Properties().apply {
    val file = rootProject.file(".env")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun envBuildConfigString(name: String): String {
    val value = envProperties.getProperty(name, "").trim()
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

android {
    namespace = "com.deepassist"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.deepassist"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "2.0"

        // Phones only: CameraX and ML Kit ship native code for every ABI otherwise
        ndk {
            // 64-bit only: TinyASR doesn't run on 32-bit phones, and their libraries were 33 MB
            abiFilters += "arm64-v8a"
        }

    }

    buildTypes {
        val keys = listOf("DEEPSEEK_API_KEY", "TAVILY_API_KEY", "META_API_KEY")
        debug {
            keys.forEach { buildConfigField("String", it, envBuildConfigString(it)) }
            buildConfigField("boolean", "TEST_HOOKS", "true")
        }
        release {
            // Anyone can read the keys out of an APK: a release never carries the developer's
            keys.forEach { buildConfigField("String", it, "\"\"") }
            isMinifyEnabled = true
            isShrinkResources = true
            buildConfigField("boolean", "TEST_HOOKS", "false")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // For your own phone: as small and light as the release, with your .env keys and the adb
        // hooks of a debug build. It installs over a debug build. Not for sharing.
        create("personal") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            signingConfig = signingConfigs.getByName("debug")
            keys.forEach { buildConfigField("String", it, envBuildConfigString(it)) }
            buildConfigField("boolean", "TEST_HOOKS", "true")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources {
        // EMA's models and the voice detector are mapped straight from the APK
        noCompress += "onnx"
        noCompress += "ort"
        // TinyASR's model is mapped straight from the APK, never copied
        noCompress += "tzf"
    }

    sourceSets {
        getByName("personal") {
            kotlin.srcDir("src/debug/kotlin")
            manifest.srcFile("src/debug/AndroidManifest.xml")
        }
    }

    testOptions {
        // Tool constructors touch a few Android classes; plain JVM tests get defaults
        unitTests.isReturnDefaultValues = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.05.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")

    implementation("androidx.camera:camera-core:1.6.2")
    implementation("androidx.camera:camera-camera2:1.6.2")
    implementation("androidx.camera:camera-lifecycle:1.6.2")
    // Bundled Latin text model: works offline and without a first-use download
    implementation("com.google.mlkit:text-recognition:16.0.1")
    debugImplementation("androidx.compose.ui:ui-tooling")


    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.14.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // EMA Lightning, the on-device Turkish voice (speech/EmaTts.kt)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    testImplementation("junit:junit:4.13.2")
}
