plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.hilt.android.plugin)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.webmini.app"
    compileSdk = 37
    compileSdkMinor = 0

    defaultConfig {
        applicationId = "com.webmini.app"
        minSdk = 24
        targetSdk = 37
        versionCode = 27
        versionName = "3.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            storeFile = file(
                System.getenv("WEBMINI_KEYSTORE")
                    ?: (rootProject.findProperty("WEBMINI_KEYSTORE") as String? ?: "no-keystore.p12")
            )
            storePassword = System.getenv("WEBMINI_KEYSTORE_PASSWORD")
                ?: (rootProject.findProperty("WEBMINI_KEYSTORE_PASSWORD") as String? ?: "")
            keyAlias = System.getenv("WEBMINI_KEY_ALIAS")
                ?: (rootProject.findProperty("WEBMINI_KEY_ALIAS") as String? ?: "")
            keyPassword = System.getenv("WEBMINI_KEY_PASSWORD")
                ?: (rootProject.findProperty("WEBMINI_KEY_PASSWORD") as String? ?: "")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
            buildConfigField("boolean", "EXPERIMENTAL", "false")
        }
        debug {
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            buildConfigField("boolean", "EXPERIMENTAL", "true")
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

kotlin {
    jvmToolchain(21)
}

hilt {
    enableAggregatingTask = true
}

dependencies {
    implementation(project(":aistudio"))
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar"))))
    implementation(libs.androidx.material)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.core.ktx)
    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)
}
