plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val emuAbi = providers.gradleProperty("emuAbi").orNull == "true"

android {
    namespace = "com.pictag.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.pictag.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 164
        versionName = "1.1"

        ndk {
            // The tagging models and the user's device are 64-bit. Shipping
            // 32-bit/x86 copies wasted ~50 MB and made the APK slower to install.
            abiFilters += "arm64-v8a"
            // Test-only: x86_64 debug build for the local emulator (release must stay arm64 only).
            if (emuAbi) abiFilters += "x86_64"
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    androidResources {
        // Store ONNX & GGUF models uncompressed inside the APK so they can be memory-mapped
        // or streamed directly without zlib decompression overhead.
        noCompress += "onnx"
        noCompress += "gguf"
    }

    // Compatibility builds reuse the existing upgrade certificate.
    val distribution = providers.gradleProperty("arcanaDistribution").orNull == "true"
    fun signingEnv(key: String) = requireNotNull(System.getenv(key)?.takeIf { it.isNotBlank() }) {
        "Distribution signing requires $key"
    }
    if (distribution) signingConfigs.create("distribution") {
        storeFile = file(signingEnv("ARCANA_KEYSTORE"))
        storePassword = signingEnv("ARCANA_STORE_PASSWORD")
        keyAlias = signingEnv("ARCANA_KEY_ALIAS")
        keyPassword = signingEnv("ARCANA_KEY_PASSWORD")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            isJniDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName(if (distribution) "distribution" else "debug")
        }
    }

    lint {
        checkReleaseBuilds = true
        abortOnError = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
            all {
                it.systemProperty(
                    "robolectric.dependency.repo.url",
                    "https://maven.aliyun.com/repository/central",
                )
            }
        }
    }

    sourceSets {
        getByName("test").resources.srcDir("$projectDir/schemas")
        // Run the same layout assertions on the JVM and on a device.
        getByName("testDebug").java.srcDir("src/androidTest/java/com/pictag/app/ui")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        jniLibs.useLegacyPackaging = false
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.3")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.core:core-ktx:1.13.1")
    // Media3 parses local containers and uses the device's video decoders.
    implementation("androidx.media3:media3-exoplayer:1.9.4")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    implementation("androidx.room:room-paging:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("androidx.paging:paging-runtime:3.3.4")
    implementation("androidx.paging:paging-compose:3.3.4")
    // 第 6 批：离线 OCR（Bundled 版，模型打包进 APK，完全不依赖 Google 服务/GMS）
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    implementation("net.zetetic:sqlcipher-android:4.6.1")
    implementation(files("libs/onnxruntime-android-1.23.2.aar"))
    // MIT 协议预编译 llama.cpp（arm64-v8a，内置 b9878），用于外置 GGUF 漫画翻译
    implementation(files("libs/llama-android-0.1.1.aar"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    testImplementation(platform("androidx.compose:compose-bom:2024.10.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.room:room-testing:2.6.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("org.robolectric:robolectric:4.13")
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
