plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Signing: CI can supply a private release key through environment variables
// (SPARTAN_KEYSTORE, SPARTAN_STORE_PASSWORD, SPARTAN_KEY_ALIAS, SPARTAN_KEY_PASSWORD).
// Without them the development key in /signing is used, so every build can
// still be installed over the previous one.
val envKeystore = System.getenv("SPARTAN_KEYSTORE")

android {
    namespace = "com.masterchief.v2"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.masterchief.v2"
        minSdk = 30
        targetSdk = 34
        versionCode = (System.getenv("SPARTAN_BUILD_NUMBER") ?: "1").toInt()
        versionName = "0.2.${System.getenv("SPARTAN_BUILD_NUMBER") ?: "0"}"
        // Only real phone CPUs: keeps the offline speech engine small.
        ndk { abiFilters += listOf("arm64-v8a") }   // the OPPO A74 5G is 64-bit; 32-bit libraries only add size
        externalNativeBuild { cmake { arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static"); targets += "spartantalk" } }
    }

    // the engine for talking without the internet
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }

    signingConfigs {
        create("spartan") {
            if (envKeystore != null) {
                storeFile = file(envKeystore)
                storePassword = System.getenv("SPARTAN_STORE_PASSWORD")
                keyAlias = System.getenv("SPARTAN_KEY_ALIAS")
                keyPassword = System.getenv("SPARTAN_KEY_PASSWORD")
            } else {
                storeFile = rootProject.file("signing/dev.keystore")
                storePassword = "spartan-dev"
                keyAlias = "spartan"
                keyPassword = "spartan-dev"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("spartan")
        }
        debug {
            signingConfig = signingConfigs.getByName("spartan")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // the safety checks in src/test run on every build: Android calls return defaults instead of failing
    testOptions { unitTests.isReturnDefaultValues = true }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs.useLegacyPackaging = true      // native libraries compressed: a smaller download for each update
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            pickFirsts += listOf("META-INF/LICENSE.md", "META-INF/NOTICE.md")
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-service:2.8.5")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")

    // Offline wake word ("Cortana" / "Chief")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.1")
    implementation("com.google.android.gms:play-services-mlkit-image-labeling:16.0.8")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.fragment:fragment-ktx:1.8.3")
    implementation("com.sun.mail:android-mail:1.6.7")
    implementation("com.sun.mail:android-activation:1.6.7")
    implementation("com.alphacephei:vosk-android:0.3.75")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    // knows the user's voice during a conversation (VoiceId)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
