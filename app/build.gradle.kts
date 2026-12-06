plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

/** Release signing comes from secrets.env (gitignored, outside the APK) — never from the repo. */
fun secretsEnv(key: String): String {
    val f = rootProject.file("secrets.env")
    if (!f.isFile) return ""
    return f.readLines().map { it.trim() }.firstOrNull { it.startsWith("$key=") }
        ?.substringAfter('=')?.trim()?.trim('"').orEmpty()
}

android {
    namespace = "app.tubereway"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.tubereway"
        minSdk = 24
        targetSdk = 36
        versionCode = 34
        versionName = "0.9.21"
    }

    signingConfigs {
        create("release") {
            val store = secretsEnv("RELEASE_STORE_FILE")
            if (store.isNotEmpty()) {
                storeFile = file(store)
                storePassword = secretsEnv("RELEASE_STORE_PASSWORD")
                keyAlias = secretsEnv("RELEASE_KEY_ALIAS")
                keyPassword = secretsEnv("RELEASE_STORE_PASSWORD")
            }
        }
    }

    // Two builds of the same app (same id and key, so either installs over the other):
    // · tv    — updates itself: downloads the new APK from GitHub and opens the installer
    //           (needs REQUEST_INSTALL_PACKAGES, declared only in src/tv/AndroidManifest.xml);
    // · phone — no install permission at all; the update notice opens the GitHub download. On phones,
    //           Google Play Protect blocked an app that installs APKs itself as «Harmful app».
    flavorDimensions += "device"
    productFlavors {
        create("tv") { dimension = "device" }
        create("phone") { dimension = "device" }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests.isReturnDefaultValues = true }
    lint { disable += "LintError"; checkReleaseBuilds = false }
}


kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
