import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// „Agent Ekran”: osobny APK z usługą ułatwień dostępu (odczyt ekranu).
// Wydzielony, bo Play Protect blokuje instalację z przeglądarki aplikacji z taką usługą;
// główny Agent aktualizuje się dzięki temu normalnie z linku.
android {
    namespace = "pl.localagent.screen"
    compileSdk = 36

    defaultConfig {
        applicationId = "pl.localagent.screen"
        minSdk = 34
        targetSdk = 36
        versionCode = (findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = "0.1.$versionCode"
    }

    // Ten sam klucz co główny Agent: wymagany przez uprawnienie „signature” do wymiany danych.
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

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
