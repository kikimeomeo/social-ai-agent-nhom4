import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) {
        f.inputStream().use { load(it) }
    }
}

fun propOrEmpty(key: String): String =
    (localProps.getProperty(key) ?: System.getenv(key) ?: "").trim().replace("\"", "\\\"")

android {
    namespace = "com.tuankiet.myapplication"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.tuankiet.myapplication"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "META_APP_ID", "\"${propOrEmpty("META_APP_ID")}\"")
        buildConfigField("String", "META_APP_SECRET", "\"${propOrEmpty("META_APP_SECRET")}\"")
        buildConfigField("String", "THREADS_APP_ID", "\"${propOrEmpty("THREADS_APP_ID")}\"")
        buildConfigField("String", "THREADS_APP_SECRET", "\"${propOrEmpty("THREADS_APP_SECRET")}\"")
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.activity.ktx)
    implementation(libs.appcompat)
    implementation(libs.constraintlayout)
    implementation(libs.material)
    implementation(libs.recyclerview)
    implementation(libs.viewpager2)
    implementation(libs.cardview)
    implementation(libs.gson)
    implementation(libs.okhttp)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.lifecycle.livedata)
    implementation(libs.work.runtime)
    implementation(libs.swiperefreshlayout)
    implementation(libs.browser)

    testImplementation(libs.junit)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.ext.junit)
}
