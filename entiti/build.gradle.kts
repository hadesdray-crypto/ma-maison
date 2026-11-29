plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "fr.hadesdray.entiti"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.hadesdray.entiti"
        minSdk = 23
        targetSdk = 35
        versionCode = (project.findProperty("codeEssai") as String?)?.toInt() ?: 10
        versionName = (project.findProperty("nomEssai") as String?) ?: "1.6.1"
        // Taille : les tablettes de la maison sont toutes en ARM ; les bibliothèques x86 (détection de visage : 19 Mo) ne servent qu'aux appareils virtuels des essais
        ndk { abiFilters += if (project.hasProperty("avecX86")) listOf("x86_64") else listOf("arm64-v8a", "armeabi-v7a") }
    }

    // bibliothèques natives compressées dans l'APK (téléchargement et mise à jour plus légers)
    packaging { jniLibs { useLegacyPackaging = true } }

    // Même clé fixe que Ma Maison : indispensable pour que les mises à jour s'installent par-dessus
    signingConfigs {
        create("fixe") {
            storeFile = file("../app/maison.keystore")
            storePassword = "ma-maison"
            keyAlias = "maison"
            keyPassword = "ma-maison"
        }
    }

    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("fixe") }
        getByName("release") {
            signingConfig = signingConfigs.getByName("fixe")
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    implementation("androidx.core:core:1.13.1")
    // Lecteur vidéo et audio synchronisé du mur (même lecteur que Ma Maison)
    implementation("com.google.android.exoplayer:exoplayer-core:2.19.1")
    implementation("com.google.android.exoplayer:exoplayer-rtsp:2.19.1")
    // Détection de visage du mode Hublot : modèle intégré à l'appli (fonctionne sans réseau)
    implementation("com.google.mlkit:face-detection:16.1.7")
}
