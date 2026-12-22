import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystoreProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "ua.brainopt.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "ua.brainopt.app"
        minSdk = 26
        targetSdk = 35
        // Версію змінюють у gradle.properties перед кожним релізом.
        versionCode = providers.gradleProperty("appVersionCode").get().toInt()
        versionName = providers.gradleProperty("appVersionName").get()
        buildConfigField("String", "UPDATE_REPO", "\"Danix1005/optbrain\"")
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) create("release") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("storePassword")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // Debug ніколи не звертається до справжнього Brain, якщо адресу не передати явно через -PapiUrl.
            val url = providers.gradleProperty("apiUrl").getOrElse("http://10.0.2.2:8099/")
            buildConfigField("String", "API_URL", "\"$url\"")
            val site = providers.gradleProperty("siteUrl").getOrElse("http://10.0.2.2:8099/")
            buildConfigField("String", "SITE_URL", "\"$site\"")
        }
        release {
            buildConfigField("String", "API_URL", "\"https://api.brain.com.ua/\"")
            buildConfigField("String", "SITE_URL", "\"https://opt.brain.com.ua/\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { localeFilters += listOf("uk") }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.material3:material3")
    // 1.1.0: новіші версії тягнуть Kotlin 2.2 і Compose, новіший за BOM.
    implementation("com.composables:icons-lucide-android:1.1.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jsoup:jsoup:1.21.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
