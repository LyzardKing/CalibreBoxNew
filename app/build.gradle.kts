import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Top of build.gradle (Module: app)
val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localProperties.load(localPropertiesFile.inputStream())
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.sqldelight)
    id("kotlin-parcelize")
}

android {
    namespace = "com.example.calibreboxnew"
    // AGP 8.13.2 requires Android 35 build tools.
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    sourceSets {
        getByName("main") {
            java.srcDirs("build/generated/sqldelight/code/CalibreMetadata/main")
        }
    }

    defaultConfig {
        applicationId = "com.example.calibreboxnew"
        minSdk = 26
        targetSdk = 36
        versionCode = 10002
        versionName = "1.2.3"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // This makes the key available in your Manifest
        manifestPlaceholders["dropboxAppKey"] = "db-${localProperties.getProperty("dropbox.key")}"

        // This makes the key available in your Kotlin code as BuildConfig.DROPBOX_APP_KEY
        buildConfigField("String", "DROPBOX_APP_KEY", "\"${localProperties.getProperty("dropbox.key")}\"")

    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlin {
        compilerOptions {
            jvmTarget = JvmTarget.JVM_11
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

sqldelight {
  databases {
    create("CalibreMetadata") {
      packageName.set("com.example.calibreboxnew.db")
    }
  }
}

dependencies {

    implementation(libs.dropbox.core.sdk)
    implementation(libs.dropbox.android.sdk)
    implementation(libs.sqldelight.android.driver)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended.android)
    implementation(libs.androidx.work.runtime.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
