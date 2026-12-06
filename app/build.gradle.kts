import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

fun signingProp(propKey: String, envKey: String): String? {
    return System.getenv(envKey)?.takeIf { it.isNotBlank() }
        ?: keystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }
}

val bundledKeystore = file("keystore/vw-mib3-signing.jks")
val envKsPath = signingProp("storeFile", "KEYSTORE_PATH")
val envKsPassword = signingProp("storePassword", "KEYSTORE_PASSWORD")
val envKsAlias = signingProp("keyAlias", "KEY_ALIAS")
val envKsKeyPassword = signingProp("keyPassword", "KEY_PASSWORD")

val useExternalSigning = !envKsPath.isNullOrBlank() &&
    File(envKsPath).exists() &&
    !envKsPassword.isNullOrBlank() &&
    !envKsAlias.isNullOrBlank() &&
    !envKsKeyPassword.isNullOrBlank()

val ksFile: File? = when {
    useExternalSigning -> File(envKsPath!!)
    bundledKeystore.exists() -> bundledKeystore
    else -> null
}
val ksPassword = if (useExternalSigning) envKsPassword else "vwmib3launcher"
val ksAlias = if (useExternalSigning) envKsAlias else "vwmib3"
val ksKeyPassword = if (useExternalSigning) envKsKeyPassword else "vwmib3launcher"
val hasPersistentSigning = ksFile != null

val resolvedVersionCode = (project.findProperty("versionCode")?.toString()?.toIntOrNull())
    ?: System.getenv("APP_VERSION_CODE")?.toIntOrNull()
    ?: 1

val resolvedVersionName = (project.findProperty("versionName")?.toString()?.takeIf { it.isNotBlank() })
    ?: System.getenv("APP_VERSION_NAME")?.takeIf { it.isNotBlank() }
    ?: "1.0.$resolvedVersionCode"

android {
    namespace = "com.vw.mib3.launcher"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.vw.mib3.launcher"
        minSdk = 26
        targetSdk = 30
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        if (hasPersistentSigning) {
            create("persistent") {
                storeFile = ksFile!!
                storePassword = ksPassword
                keyAlias = ksAlias
                keyPassword = ksKeyPassword
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        debug {
            if (hasPersistentSigning) {
                signingConfig = signingConfigs.getByName("persistent")
            }
        }
        release {
            isMinifyEnabled = false
            if (hasPersistentSigning) {
                signingConfig = signingConfigs.getByName("persistent")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        compose = true
        aidl = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // Core & Lifecycle
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")

    // Jetpack Compose
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Room Database (Maintenance logs + Motion Artwork Cache)
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // DataStore Preferences
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // WorkManager (Wi-Fi Only Motion Artwork Caching)
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // Media3 / ExoPlayer (Silent looping animated album covers + HLS fallback)
    val media3Version = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")

    // Networking (Retrofit + OkHttp + Gson)
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
