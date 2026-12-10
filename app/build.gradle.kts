plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.health_app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        // A biblioteca de IA traz ~100 MB de código nativo por arquitetura; mantém só celulares
        // ARM 64 bits e o emulador x86_64
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        applicationId = "com.example.health_app"
        minSdk = 26
        targetSdk = 37
        versionCode = 2
        versionName = "1.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    val work_version = "2.12.0"

    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)

    // API HEALTH CONNECTION
    implementation(libs.androidx.connect.client)

    // IA local (protótipo): MediaPipe LLM Inference roda o Gemma no aparelho, sem internet
    implementation(libs.mediapipe.tasks.genai)
    // Leitura do manifest.json dos pacotes de modelo (API de árvore, sem plugin de serialização)
    implementation(libs.kotlinx.serialization.json)

    // Kotlin + coroutines (Workers)
    implementation("androidx.work:work-runtime-ktx:${work_version}")

    // Recursos adicionais do Kotlin
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
}