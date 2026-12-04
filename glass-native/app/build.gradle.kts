import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val bridgeLibs: String = (project.findProperty("glassx.bridgeLibs") as String?) ?: "../android/jniLibs"
val otaManifestUrl: String = (project.findProperty("glassx.otaManifestUrl") as String?) ?: ""

// ---- signing: one key for debug and release, kept outside git -----------------
val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore/keystore.properties")
    if (file.exists()) file.inputStream().use(::load)
}
val storeFile = keystoreProps.getProperty("storeFile")?.let { rootProject.file("keystore/$it") }
val hasReleaseKey = storeFile != null && storeFile.exists() && keystoreProps.getProperty("storePass") != null

val appVersionCode: Int = (project.findProperty("glassx.versionCode") as String?)?.toIntOrNull() ?: 1
val appVersionName: String = (project.findProperty("glassx.versionName") as String?) ?: "1.0.0"

android {
    namespace = "com.ctomall.glassx"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.ctomall.glassx"
        minSdk = 26
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "OTA_MANIFEST_URL", "\"$otaManifestUrl\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("glassx") {
            if (hasReleaseKey && storeFile != null) {
                storeFile = storeFile
                storePassword = keystoreProps.getProperty("storePass")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPass")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            // Same key as release so a debug build can be upgraded by OTA too.
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("glassx")
        }
        getByName("release") {
            isMinifyEnabled = false
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("glassx")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // Android 6+ loads page-aligned .so straight from the APK.
            useLegacyPackaging = false
        }
    }
}

androidComponents {
    onVariants { variant ->
        val suffix = variant.name.replaceFirstChar { it.uppercase() }
        // The Rust bridge (.so) is read from the sibling build output, never committed.
        val copyBridge = tasks.register<Copy>("copyBridge$suffix") {
            from(bridgeLibs)
            include("arm64-v8a/*.so", "x86_64/*.so")
            into(layout.projectDirectory.dir("src/main/jniLibs"))
        }
        tasks.named("preBuild") { dependsOn(copyBridge) }
        tasks.register<Delete>("cleanJniLibs$suffix") {
            delete(layout.projectDirectory.dir("src/main/jniLibs"))
        }
    }
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
}
