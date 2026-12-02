import java.util.Properties

plugins {
    alias(libs.plugins.agp.app)
}

val localProperties = Properties().apply {
    rootProject.file("local.properties")
        .takeIf { it.isFile }
        ?.inputStream()
        ?.use { load(it) }
}

fun signingProperty(propName: String, envName: String): String? =
    localProperties.getProperty(propName)?.takeIf { it.isNotBlank() }
        ?: System.getenv(envName)?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingProperty("androidStoreFile", "ANDROID_STORE_FILE")
val releaseStorePassword = signingProperty("androidStorePassword", "ANDROID_STORE_PASSWORD")
val releaseKeyAlias = signingProperty("androidKeyAlias", "ANDROID_KEY_ALIAS")
val releaseKeyPassword = signingProperty("androidKeyPassword", "ANDROID_KEY_PASSWORD")
val hasReleaseSigning = releaseStoreFile != null

if (hasReleaseSigning) {
    val store = file(releaseStoreFile!!)
    require(store.isFile) { "Release keystore not found: ${store.absolutePath}" }
    require(!releaseStorePassword.isNullOrBlank()) { "Missing androidStorePassword / ANDROID_STORE_PASSWORD" }
    require(!releaseKeyAlias.isNullOrBlank()) { "Missing androidKeyAlias / ANDROID_KEY_ALIAS" }
    require(!releaseKeyPassword.isNullOrBlank()) { "Missing androidKeyPassword / ANDROID_KEY_PASSWORD" }
}

val kissLatest = providers.gradleProperty("kissLatest").map(String::toBoolean).orElse(false)
val buildKissAssets = tasks.register<Exec>("buildKissAssets") {
    val adapter = rootProject.layout.projectDirectory.dir("kiss")
    val latest = kissLatest.get()
    inputs.dir(adapter)
    inputs.property("latest", latest)
    outputs.dir(layout.buildDirectory.dir("generated/kissAssets"))
    outputs.upToDateWhen { !latest }
    commandLine(listOf("node", adapter.file("build.mjs").asFile.absolutePath) + if (latest) listOf("--latest") else emptyList())
}

tasks.named("preBuild") { dependsOn(buildKissAssets) }

android {
    namespace = "icu.nullptr.polyglot"

    defaultConfig {
        applicationId = "io.github.ffdvdgd.ktranslateryt"
        versionCode = 1
        versionName = "0.1.0"
        minSdk = 28
        targetSdk = 37
        compileSdk = 37
    }

    sourceSets.getByName("main").assets.directories.add("build/generated/kissAssets")

    buildFeatures {
        buildConfig = true
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    compileOnly(libs.libxposed.api)
    implementation(libs.dexkit)
    implementation(libs.okhttp)
    implementation(libs.webkit)
}
