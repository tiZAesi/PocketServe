plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.tizaesi.landropserver"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.tizaesi.landropserver"
        minSdk = 26
        targetSdk = 35
        versionCode = 32
        versionName = "3.2.0"

        // 保留全部内置语言（zh 覆盖简/繁/粤），避免 aapt 裁掉其它语种
        resourceConfigurations += listOf("zh", "zh-rTW", "zh-rHK", "en", "ru", "ja", "eo")
    }

    val releaseKeystore = file("landrop-release.jks")

    signingConfigs {
        create("release") {
            // The keystore is intentionally not committed. See README for generating your own.
            if (releaseKeystore.exists()) {
                storeFile = releaseKeystore
                storePassword = System.getenv("LANDROP_STORE_PASSWORD") ?: "landrop2024"
                keyAlias = System.getenv("LANDROP_KEY_ALIAS") ?: "landrop"
                keyPassword = System.getenv("LANDROP_KEY_PASSWORD") ?: "landrop2024"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            if (releaseKeystore.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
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
        viewBinding = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json"
            )
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.google.zxing:core:3.5.3")
    // 内置 JS 引擎：没有 Termux 也能跑后端逻辑片段
    implementation("org.mozilla:rhino:1.7.15")

    testImplementation("junit:junit:4.13.2")
}
