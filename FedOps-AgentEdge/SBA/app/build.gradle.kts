import java.net.URI
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    id("com.google.protobuf") version "0.9.4"
}

// R11: Debug-only TLS configuration; no lab CA in production artifacts.
val fedopsLabCaPath = providers.gradleProperty("fedopsLabCaFile").orNull
val fedopsLabDomain = providers.gradleProperty("fedopsLabDomain").orNull
require((fedopsLabCaPath == null) == (fedopsLabDomain == null)) {
    "fedopsLabCaFile and fedopsLabDomain must be supplied together"
}
val fedopsFlowerLabSuffix = providers.gradleProperty("fedopsFlowerLabSuffix").orNull
require(fedopsFlowerLabSuffix == null || (
    fedopsLabCaPath != null &&
    fedopsFlowerLabSuffix.matches(Regex("[a-z0-9-]+(\\.[a-z0-9-]+)+"))
)) { "Flower lab trust requires a valid suffix and the existing debug CA" }
val fedopsFlowerLabFixedHost = providers.gradleProperty("fedopsFlowerLabFixedHost").orNull
require(fedopsFlowerLabFixedHost == null || (
    fedopsFlowerLabSuffix != null &&
    fedopsFlowerLabFixedHost.matches(Regex("[a-z0-9-]+(\\.[a-z0-9-]+)+")) &&
    fedopsFlowerLabFixedHost.endsWith(".$fedopsFlowerLabSuffix")
)) { "Fixed Flower lab host must be explicitly configured within the existing debug trust suffix" }
val fedopsFlowerLabApiOrigin = providers.gradleProperty("fedopsFlowerLabApiOrigin").orNull
require(fedopsFlowerLabApiOrigin == null || (
    fedopsFlowerLabFixedHost != null &&
    URI(fedopsFlowerLabApiOrigin).let { origin ->
        origin.scheme == "https" && origin.host == fedopsLabDomain &&
            origin.port in -1..65535 && origin.port != 0 &&
            origin.rawAuthority == origin.host + (if (origin.port == -1) "" else ":${origin.port}") &&
            origin.rawPath.isEmpty() && origin.rawQuery == null && origin.rawFragment == null
    }
)) { "Separate Flower debug ingress requires the exact configured HTTPS API origin" }
val fedopsTlsRes = layout.buildDirectory.dir("generated/fedopsDebugTls/res")
val generateFedOpsDebugTls = tasks.register("generateFedOpsDebugTls") {
    inputs.property("labDomain", fedopsLabDomain ?: "")
    inputs.property("flowerLabFixedHost", fedopsFlowerLabFixedHost ?: "")
    if (fedopsLabCaPath != null) inputs.file(file(fedopsLabCaPath))
    outputs.dir(fedopsTlsRes)
    doLast {
        val dest = fedopsTlsRes.get().asFile
        dest.deleteRecursively()
        val xmlDir = dest.resolve("xml").apply { mkdirs() }
        val domain = fedopsLabDomain
        val domainConfig = if (domain != null) {
            require(domain.matches(Regex("[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+"))) { "Invalid lab DNS domain" }
            val ca = file(requireNotNull(fedopsLabCaPath))
            val cert = ca.inputStream().use {
                CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
            }
            require(cert.basicConstraints >= 0) { "Lab certificate is not a CA" }
            cert.checkValidity()
            val rawDir = dest.resolve("raw").apply { mkdirs() }
            ca.copyTo(rawDir.resolve("fedops_lab_ca.crt"), overwrite = true)
            val apiTrust = """<domain-config cleartextTrafficPermitted="false"><domain includeSubdomains="true">$domain</domain><trust-anchors><certificates src="system"/><certificates src="@raw/fedops_lab_ca"/></trust-anchors></domain-config>"""
            val fixedTrust = fedopsFlowerLabFixedHost
                ?.takeUnless { it.equals(domain, ignoreCase = true) || it.endsWith(".$domain", ignoreCase = true) }
                ?.let { fixed ->
                    """<domain-config cleartextTrafficPermitted="false"><domain includeSubdomains="false">$fixed</domain><trust-anchors><certificates src="system"/><certificates src="@raw/fedops_lab_ca"/></trust-anchors></domain-config>"""
                }.orEmpty()
            apiTrust + fixedTrust
        } else ""
        xmlDir.resolve("fedops_r11_strict_network_security_config.xml").writeText(
            """<network-security-config><base-config cleartextTrafficPermitted="false"><trust-anchors><certificates src="system"/></trust-anchors></base-config>$domainConfig</network-security-config>"""
        )
    }
}

android {
    sourceSets.getByName("debug").res.srcDir(fedopsTlsRes)
    sourceSets.getByName("main").java.srcDir("../data-contract/src/main/kotlin")
    namespace = "com.example.llamacppondevice"
    compileSdk = 36
    ndkVersion = "29.0.13113456"

    defaultConfig {
        applicationId = "com.example.llamacppondevice"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        // ABI remains 2.2.0 until native generic-regression installation probes pass.
        // Merely parsing a new contract must never certify an Android device.
        buildConfigField("String", "FEDOPS_ANDROID_RUNTIME_ABI", "\"2.2.0\"")
        externalNativeBuild { cmake { cppFlags += "-std=c++17" } }
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
//APP VISIBLE OPTION
        val enabled = (project.findProperty("launcherEnabled") as String?)?.toBoolean() ?: true
        manifestPlaceholders["launcherEnabled"] = enabled
    }

    buildTypes {
        debug {
            // Opt-in only for real-device ABI commissioning. Release stays on the verified baseline.
            if (providers.gradleProperty("fedopsRegressionRuntimeProbe").orNull == "true") {
                buildConfigField("String", "FEDOPS_ANDROID_RUNTIME_ABI", "\"3.0.0\"")
            }
            buildConfigField("String", "FEDOPS_FLOWER_LAB_SUFFIX", "\"${fedopsFlowerLabSuffix.orEmpty()}\"")
            buildConfigField("String", "FEDOPS_FLOWER_LAB_FIXED_HOST", "\"${fedopsFlowerLabFixedHost.orEmpty()}\"")
            buildConfigField("String", "FEDOPS_FLOWER_LAB_API_ORIGIN", "\"${fedopsFlowerLabApiOrigin.orEmpty()}\"")
            buildConfigField("boolean", "FEDOPS_DEBUG_USB", (providers.gradleProperty("fedopsDebugUsb").orNull == "true").toString())
        }
        release {
            buildConfigField("String", "FEDOPS_FLOWER_LAB_SUFFIX", "\"\"")
            buildConfigField("String", "FEDOPS_FLOWER_LAB_FIXED_HOST", "\"\"")
            buildConfigField("String", "FEDOPS_FLOWER_LAB_API_ORIGIN", "\"\"")
            buildConfigField("boolean", "FEDOPS_DEBUG_USB", "false")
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
    buildFeatures {
        buildConfig = true
        compose = true
        aidl = true
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.31.6" } }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

tasks.matching { it.name in setOf("preDebugBuild", "mergeDebugResources", "packageDebugResources", "mapDebugSourceSetPaths", "generateDebugResources") }.configureEach {
    dependsOn(generateFedOpsDebugTls)
}

dependencies {
    implementation(project(":lib"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation("androidx.compose.material:material-icons-extended:1.7.6")

    // Room 데이터베이스
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // PDF 처리
    implementation(libs.pdfbox.android)

    // ONNX Runtime inference + on-device training APIs
    implementation("com.microsoft.onnxruntime:onnxruntime-training-android:1.19.2")

    // Gson for JSON parsing
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.grpc:grpc-okhttp:1.65.1")
    implementation("io.grpc:grpc-protobuf-lite:1.65.1")
    implementation("io.grpc:grpc-stub:1.65.1")
    implementation("javax.annotation:javax.annotation-api:1.3.2")
    implementation("com.google.protobuf:protobuf-javalite:3.25.3")

    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:3.25.3"
    }
    plugins {
        create("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:1.65.1"
        }
    }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                create("java") {
                    option("lite")
                }
            }
            task.plugins {
                create("grpc") {
                    option("lite")
                }
            }
        }
    }
}
