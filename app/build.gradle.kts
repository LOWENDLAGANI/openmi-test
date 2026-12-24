import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val localProps = rootProject.file("local.properties")
    .takeIf { it.exists() }
    ?.let { f -> Properties().apply { f.inputStream().use(::load) } }

val keystore = rootProject.file("keystore.properties")
    .takeIf { it.exists() }
    ?.let { f -> Properties().apply { f.inputStream().use(::load) } }

fun prop(key: String, default: String): String =
    System.getenv(key)?.takeIf { it.isNotBlank() }
        ?: localProps?.getProperty(key)?.takeIf { it.isNotBlank() }
        ?: default

val appVersionName = prop("OPENMI_VERSION_NAME", "1.7.2")
// Permanent 10-ASCII-character applicationId matching `com.termux` (10 bytes)
// so `/data/data/com.termux` can be patched in-place to `/data/data/app.openmi`
// without shifting byte offsets in compiled binaries.
val appId = "app.openmi"
require(appId.length == 10 && appId.all { it.code in 0x21..0x7E }) {
    "applicationId must be exactly 10 printable ASCII characters (got '$appId', len=${appId.length})."
}
val computedVersionCode = run {
    val overrideCode = System.getenv("OPENMI_VERSION_CODE")?.toIntOrNull()
    if (overrideCode != null && overrideCode > 0) {
        overrideCode
    } else {
        val parts = appVersionName.removePrefix("v").substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
        val major = parts.getOrElse(0) { 1 }
        val minor = parts.getOrElse(1) { 2 }
        val patch = parts.getOrElse(2) { 0 }
        (major * 10000 + minor * 100 + patch).coerceAtLeast(10200)
    }
}

android {
    namespace = "com.minetallest.openmi"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = appId
        minSdk = 24
        // Pinned to 28 so Android 10+ W^X SELinux allows direct execve() of native Termux binaries in files/usr/bin.
        targetSdk = 28
        versionCode = computedVersionCode
        versionName = appVersionName

        resValue("string", "app_package_id", appId)

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }

        val supabaseUrl = prop("OPENMI_SUPABASE_URL", "https://umjlmqeghfrfpduhkits.supabase.co")
        val supabaseKey = prop("OPENMI_SUPABASE_KEY", "sb_publishable_5VfWWlMRio4X-dCfq8IZnw_oYPbh6db")
        val bootstrapRepo = prop("OPENMI_BOOTSTRAP_REPO", "termux/termux-packages")
        val bootstrapTag = prop("OPENMI_BOOTSTRAP_TAG", "latest")
        val githubRepo = prop("OPENMI_GITHUB_REPO", "LOWENDLAGANI/Openmi-Android")

        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_KEY", "\"$supabaseKey\"")
        buildConfigField("String", "BOOTSTRAP_REPO", "\"$bootstrapRepo\"")
        buildConfigField("String", "BOOTSTRAP_TAG", "\"$bootstrapTag\"")
        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")
        buildConfigField("String", "TERMUX_PREFIX_APP_ID", "\"$appId\"")
    }

    signingConfigs {
        val envKeystorePath = System.getenv("OPENMI_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
        val resolvedStoreFile = envKeystorePath?.let { rootProject.file(it) }
            ?: keystore?.getProperty("storeFile")?.let { rootProject.file(it) }
        val resolvedStorePass = System.getenv("OPENMI_STORE_PASSWORD")?.takeIf { it.isNotBlank() }
            ?: keystore?.getProperty("storePassword")
        val resolvedKeyAlias = System.getenv("OPENMI_KEY_ALIAS")?.takeIf { it.isNotBlank() }
            ?: keystore?.getProperty("keyAlias")
        val resolvedKeyPass = System.getenv("OPENMI_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
            ?: resolvedStorePass
            ?: keystore?.getProperty("keyPassword")

        if (resolvedStoreFile != null && resolvedStoreFile.exists() && !resolvedStorePass.isNullOrBlank() && !resolvedKeyAlias.isNullOrBlank()) {
            create("release") {
                storeFile = resolvedStoreFile
                storePassword = resolvedStorePass
                keyAlias = resolvedKeyAlias
                keyPassword = resolvedKeyPass ?: resolvedStorePass
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    packaging {
        jniLibs.useLegacyPackaging = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        // targetSdk is intentionally pinned to 28 for Android 10+ W^X native Termux execution (sideload/GitHub distribution).
        disable += "ExpiredTargetSdkVersion"
    }
}

val hasReleaseSigningConfig = android.signingConfigs.findByName("release") != null
gradle.taskGraph.whenReady {
    val requestsReleaseBuild = allTasks.any { task ->
        task.project == project && (
            task.name.startsWith("assembleRelease") ||
                task.name.startsWith("bundleRelease") ||
                task.name.startsWith("packageRelease") ||
                task.name.startsWith("validateSigningRelease")
            )
    }
    if (requestsReleaseBuild && !hasReleaseSigningConfig) {
        throw GradleException(
            "Release signing is not configured. Refusing to build an unsigned or debug-signed release APK. " +
                "Set OPENMI_KEYSTORE_BASE64 (in CI) or OPENMI_KEYSTORE_PATH / keystore.properties along with " +
                "OPENMI_STORE_PASSWORD, OPENMI_KEY_ALIAS, and OPENMI_KEY_PASSWORD.",
        )
    }
}

dependencies {
    implementation(project(":terminal-emulator"))
    implementation(project(":terminal-view"))

    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3:1.5.0-beta01")
    implementation("androidx.compose.material3:material3-adaptive-navigation-suite:1.5.0-beta01")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.0")
    implementation("io.coil-kt.coil3:coil-compose:3.6.3")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.6.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

kotlin {
    compilerOptions {
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
            "androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "androidx.compose.foundation.ExperimentalFoundationApi",
            "androidx.compose.animation.ExperimentalSharedTransitionApi",
            "kotlinx.coroutines.ExperimentalCoroutinesApi",
        )
    }
}
