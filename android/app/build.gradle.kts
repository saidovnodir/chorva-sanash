plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "uz.chorva.sanash"
    compileSdk = 35

    defaultConfig {
        applicationId = "uz.chorva.sanash"
        minSdk = 24
        targetSdk = 35
        // Har bir GitHub yig'ilishi raqami bo'yicha versiya (yangilash oddiy o'rnatish bilan bo'lishi uchun)
        val run = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
        versionCode = 100 + run
        versionName = "build-$run"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    androidResources {
        noCompress += "onnx"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Kamera
    val camerax = "1.4.0"
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    // Telefonning o'zida sun'iy intellekt (internetsiz)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
}

// GitHub'da (CI) yig'ishdan oldin qo'y va echkini taniydigan modelni tayyorlash
val prepareModel by tasks.registering(Exec::class) {
    onlyIf { System.getenv("CI") == "true" }
    workingDir = rootProject.projectDir.parentFile
    commandLine("bash", "tools/prepare_model.sh")
    isIgnoreExitValue = true
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(prepareModel) }
