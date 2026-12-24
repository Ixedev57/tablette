plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "fr.ixedev.tablette"
    compileSdk = 34

    defaultConfig {
        applicationId = "fr.ixedev.tablette"
        minSdk = 26
        targetSdk = 33
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
        // x86_64 pour le PC HP (Bliss OS), arm64 pour une future clé HDMI Android
        ndk { abiFilters += listOf("x86_64", "arm64-v8a") }
    }

    // Même clé à chaque version : les mises à jour s'installent par-dessus
    signingConfigs {
        create("perso") {
            storeFile = file("tablette.keystore")
            storePassword = "tablette"
            keyAlias = "tablette"
            keyPassword = "tablette"
        }
    }

    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("perso") }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("perso")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    packaging { jniLibs { useLegacyPackaging = true } }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    // Moteur de VLC : décodage vidéo logiciel, fonctionne sur le HP là où le lecteur d'Android échoue
    implementation("org.videolan.android:libvlc-all:3.6.0")
    // Partage du fichier de mise à jour avec l'installateur d'Android
    implementation("androidx.core:core:1.12.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
