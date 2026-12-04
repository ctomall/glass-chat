import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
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
val hasReleaseKey = storeFile != null && storeFile.exists &&
    keystoreProps.getProperty("storePass") != null

val appVersionCode: Int = (project.findProperty("glassx.versionCode") as String?)?.toIntOrNull() ?: 1
val appVersionName: String = (project.findProperty("glassx.versionName") as String?) ?: "1.0.0"

androidApplication {
    namespace = "com.ctomall.glassx"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.ctomall.glassx"
        minSdk = 26
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName
    }

    buildFeatures {
        buildConfig = true
    }
    buildTypes {
        getByName("debug") {
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("glassx")
        }
        getByName("release") {
            isMinifyEnabled = false
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("glassx")
        }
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
    packaging {
        jniLibs {
            // Android 6+ loads page-aligned .so straight from the APK.
            useLegacyPackaging = false
        }
    }
}

androidResources {
    // JNI symbols in the Rust bridge are compiled for com.glass.chat.WaNative
    noCompress += listOf("ogg")
}

androidComponents {
    onVariants { variant ->
        val copyBridge = tasks.register<Copy>("copyBridge${variant.name.replaceFirstChar { it.uppercase() }}") {
            from(bridgeLibs)
            include("arm64-v8a/*.so", "x86_64/*.so")
            into(layout.projectDirectory.dir("src/main/jniLibs"))
        }
        tasks.named("preBuild") { dependsOn(copyBridge) }
        // The native build fails clearly when the Rust bridge is missing.
        tasks.register<Delete>("cleanJniLibs${variant.name.replaceFirstChar { it.uppercase() }}") {
            delete(layout.projectDirectory.dir("src/main/jniLibs"))
        }
    }
}

kotlin {
    jvmToolchain(17)
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
}
