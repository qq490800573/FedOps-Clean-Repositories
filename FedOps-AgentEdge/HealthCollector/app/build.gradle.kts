import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.example.healthcollector"
    compileSdk = 35   // 36 ?꾨━酉곌? ?꾨땲硫?35濡?沅뚯옣(36 ?곕젮硫?SDK ?ㅼ튂 ?꾩슂)

    defaultConfig {
        applicationId = "com.example.healthcollector"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "FEDOPS_TRUSTED_SBA_CERT_SHA256", "\"\"")

        val localProperties = Properties()
        val localPropertiesFile = rootProject.file("local.properties")
        if (localPropertiesFile.exists()) {
            localPropertiesFile.inputStream().use(localProperties::load)
        }
        val openWeatherApiKey = localProperties.getProperty("OPENWEATHER_API_KEY", "")
        buildConfigField("String", "OPENWEATHER_API_KEY", "\"$openWeatherApiKey\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }

    sourceSets.getByName("main") {
        aidl.srcDirs("src/main/aidl")
        java.srcDir("../../SBA/data-contract/src/main/kotlin")
    }

    buildTypes {
        getByName("debug") {
            val pin = project.providers.environmentVariable("FEDOPS_TRUSTED_SBA_CERT_SHA256").orElse("").get()
            require(pin.isEmpty() || pin.matches(Regex("[a-f0-9]{64}"))) { "Invalid configured SBA certificate SHA-256" }
            buildConfigField("String", "FEDOPS_TRUSTED_SBA_CERT_SHA256", "\"$pin\"")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
}

dependencies {
    // AndroidX 湲곕낯
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.7")
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // Room Database
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    // Health Connect
    implementation("androidx.health.connect:connect-client:1.1.0-alpha12")

    // ?뚯뒪??
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}
