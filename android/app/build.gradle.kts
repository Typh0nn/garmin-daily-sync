import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "pl.localagent"
    compileSdk = 36

    defaultConfig {
        applicationId = "pl.localagent"
        minSdk = 34
        targetSdk = 36
        // CI podaje numer buildu, żeby każda wersja instalowała się jako aktualizacja.
        versionCode = (findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = "0.1.$versionCode"
        // Tylko Pixel (arm64): bez tego biblioteki MediaPipe dla 4 architektur dają APK ~150 MB.
        ndk { abiFilters += "arm64-v8a" }
    }

    // Stały klucz podpisu (CI: sekret AGENT_DEBUG_KEYSTORE_B64 → plik → AGENT_KEYSTORE).
    // Bez niego build używa losowego klucza debug i nie nadaje się do aktualizacji na telefonie.
    signingConfigs {
        getByName("debug") {
            System.getenv("AGENT_KEYSTORE")?.let {
                storeFile = file(it)
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    // Model YAMNet musi leżeć w assets bez kompresji (mapowanie pamięci przez MediaPipe).
    androidResources {
        noCompress += "tflite"
    }

    // Backend NPU ładuje bibliotekę dispatch (libLiteRtDispatch_GoogleTensor.so) po ścieżce
    // z nativeLibraryDir — biblioteki muszą być rozpakowane przy instalacji.
    packaging {
        jniLibs { useLegacyPackaging = true }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    // Klasyfikacja dźwięku otoczenia (YAMNet) na urządzeniu.
    implementation("com.google.mediapipe:tasks-audio:1.2.3")

    // Gemma 4 na urządzeniu (LiteRT-LM) + biblioteka NPU dla Google Tensor (Pixel 10: TPU).
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.0")
    implementation("com.google.ai.edge.litert:litert-npu-runtime-google-tensor:2.4.1")
    // Interpreter LiteRT dla modelu rozpoznawania mówcy (WeSpeaker; plik pobierany w CI).
    implementation("com.google.ai.edge.litert:litert:2.4.0")

    testImplementation("junit:junit:4.13.2")
}
