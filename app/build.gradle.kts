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

fun localProperty(name: String): String? =
    localProperties.getProperty(name)?.takeIf { it.isNotBlank() }

val hasSigningConfig = localProperty("androidStoreFile") != null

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

    signingConfigs {
        if (hasSigningConfig) {
            create("release") {
                storeFile = file(localProperty("androidStoreFile")!!)
                storePassword = localProperty("androidStorePassword")
                keyAlias = localProperty("androidKeyAlias")
                keyPassword = localProperty("androidKeyPassword")
            }
        }
    }

    buildTypes {
        if (hasSigningConfig) {
            all {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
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
