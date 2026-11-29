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
        versionCode = (project.findProperty("codeEssai") as String?)?.toInt() ?: 14
        versionName = (project.findProperty("nomEssai") as String?) ?: "1.7.2"
        // Un APK par architecture : -Parch=arm64-v8a, -Parch=armeabi-v7a ou -Parch=x86_64 (appareils virtuels des essais) ; la détection de visage
        // n'est plus embarquée (services Google Play, repli sur le détecteur d'Android) : plus de bibliothèque native propre à l'appli
        ndk { abiFilters += listOf((project.findProperty("arch") as String?) ?: "arm64-v8a") }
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
    // Détection de visage du mode Hublot : ML Kit fourni par les services Google Play (rien d'embarqué) ; repli : détecteur intégré d'Android
    implementation("com.google.android.gms:play-services-mlkit-face-detection:17.1.0")
}
