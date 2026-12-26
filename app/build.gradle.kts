plugins {
    id("com.android.application") version "9.5.2"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
}

fun setting(name: String) = providers.gradleProperty(name).orElse(providers.environmentVariable(name)).orNull

android {
    namespace = "plateit"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "app.plateit.local"
        minSdk = 26
        targetSdk = 35
        versionCode = setting("PLATEIT_VERSION_CODE")?.toInt() ?: 1
        versionName = setting("PLATEIT_VERSION_NAME") ?: providers.gradleProperty("baseVersion").get()
    }
    val signing = setting("KEYSTORE_PATH")?.let { path ->
        signingConfigs.create("distribution") {
            storeFile = rootProject.file(path)
            storePassword = requireNotNull(setting("KEYSTORE_PASSWORD"))
            keyAlias = requireNotNull(setting("KEY_ALIAS"))
            keyPassword = requireNotNull(setting("KEY_PASSWORD"))
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            signingConfig = signing
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}
dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.camera:camera-core:1.4.2")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.fragment:fragment:1.8.9")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("com.google.code.gson:gson:2.13.2")
    testImplementation("junit:junit:4.13.2")
}
