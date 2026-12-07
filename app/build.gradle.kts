// Application Module Build File
// ------------------------------
// This file configures the build settings, compilation variables, 
// and external dependencies for our Android App.

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android") version "2.3.21"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.21"
}

android {
    // Unique package identifier for resources and tooling
    namespace = "com.edge.llm.server"
    
    // The Android SDK version used to compile this application
    compileSdk = 34

    defaultConfig {
        // Unique application ID deployed to devices (cannot overlap with other apps on the device)
        applicationId = "com.edge.llm.server"
        
        // Minimum SDK set to 29 (Android 10.0) as per docs/daemon-stability-guidelines.md
        // Ensures suitability for older, dedicated repurposable hardware.
        minSdk = 29
        
        // Target SDK set to 34 (Android 14.0) to comply with modern background service policies
        targetSdk = 34
        
        val ciVersionCode = providers.gradleProperty("versionCode").orNull?.toIntOrNull()

        // Version codes for app updates (monotonic in CI via -PversionCode)
        versionCode = ciVersionCode ?: 7
        versionName = "2.4.1"

        // Package only 64-bit ARM native libs (shrinks APK from ~210 MB to ~55 MB)
        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        getByName("debug") {
            val envKeystore = System.getenv("SIGNING_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
            if (envKeystore != null) {
                storeFile = file(envKeystore)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD") ?: "android"
                keyAlias = System.getenv("SIGNING_KEY_ALIAS") ?: "androiddebugkey"
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD") ?: "android"
                System.getenv("SIGNING_STORE_TYPE")?.takeIf { it.isNotBlank() }?.let { storeType = it }
            } else {
                storeFile = file("dev-debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        // Target Java 17, standard for modern AGP and Kotlin Android builds
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // AndroidX Core KT Extensions: Standard Kotlin extensions for common Android classes
    implementation("androidx.core:core-ktx:1.12.0")
    
    // AppCompat: Ensures UI elements and Activity features are backwards-compatible
    implementation("androidx.appcompat:appcompat:1.6.1")
    
    // Material Components: Essential library for standard Google UI components
    implementation("com.google.android.material:material:1.11.0")

    // Ktor Server Core & CIO Engine
    implementation("io.ktor:ktor-server-core:3.4.3")
    implementation("io.ktor:ktor-server-cio:3.4.3")
    
    // Ktor Content Negotiation and Kotlinx JSON serialization
    implementation("io.ktor:ktor-server-content-negotiation:3.4.3")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.4.3")

    // Kotlinx Coroutines explicitly aligned to 1.11.0
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // Official LiteRT-LM Android SDK for on-device inference (0.18.1 aligned with Google AI Edge Gallery & AGP 8.2 D8)
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.18.1")

    // ONNX Runtime Mobile for selectable CPU embeddings, reranker and NER/PII models
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")

    // Google ML Kit on-device bundled Latin OCR
    implementation("com.google.mlkit:text-recognition:16.0.1")

    // Basic Testing Frameworks (needed for standard template structure)
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
}
