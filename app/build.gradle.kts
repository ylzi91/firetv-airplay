plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Firma di release: percorso e password stanno fuori dal repository, in ~/.gradle/gradle.properties
// oppure in variabili d'ambiente con gli stessi nomi.
fun secret(name: String): String? =
    providers.gradleProperty(name).orElse(providers.environmentVariable(name)).orNull

val keystorePath = secret("FUOCOARIA_KEYSTORE")
if (keystorePath == null) {
    logger.warn("FUOCOARIA_KEYSTORE non impostata: l'APK di release non verrà firmato.")
}

android {
    namespace = "io.github.ylzi91.fuocoariatv"
    compileSdk = 36
    buildToolsVersion = "36.1.0"
    ndkVersion = "27.3.13750724"

    defaultConfig {
        applicationId = "io.github.ylzi91.fuocoariatv"
        minSdk = 28 // Fire OS 7 = Android 9
        targetSdk = 36 // richiesto da Amazon per Fire OS 16
        versionCode = 9
        versionName = "1.1.1"

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                // codice nativo ottimizzato anche nell'APK di debug
                arguments += listOf("-DCMAKE_BUILD_TYPE=RelWithDebInfo", "-DANDROID_STL=none")
            }
        }
    }

    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = secret("FUOCOARIA_KEYSTORE_PASSWORD")
                keyAlias = secret("FUOCOARIA_KEY_ALIAS")
                keyPassword = secret("FUOCOARIA_KEY_PASSWORD")
                enableV1Signing = true // richiesta dalla documentazione di Amazon
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
        }
    }

    lint {
        checkReleaseBuilds = true
        abortOnError = false // vogliamo vedere tutti gli avvisi in un colpo solo
    }

    buildFeatures {
        buildConfig = true // serve a mostrare versionName/versionCode nella schermata Informazioni
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
