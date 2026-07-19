import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localGitSha = providers.exec {
    commandLine("git", "rev-parse", "--short=12", "HEAD")
}.standardOutput.asText.get().trim()

// Versioning policy: versionCode = first-parent commit count, so every commit on the main line
// produces a strictly increasing, reproducible code; versionName carries it for diagnostics.
val gitCommitCount = providers.exec {
    commandLine("git", "rev-list", "--count", "--first-parent", "HEAD")
}.standardOutput.asText.get().trim().toIntOrNull() ?: 1

// This is an app-owned gateway URL, never an OpenAI API key. Production builds must use HTTPS;
// debug builds may use loopback through `adb reverse` for the Mac development proxy.
val aiGatewayBaseUrl = providers.gradleProperty("LOCAL_CONNECT_AI_BASE_URL").orElse("").get()
val escapedAiGatewayBaseUrl = aiGatewayBaseUrl
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")

android {
    namespace = "com.localconnect.speedtest"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.localconnect.speedtest"
        minSdk = 26
        targetSdk = 34
        versionCode = gitCommitCount
        versionName = "0.1.$gitCommitCount"
        buildConfigField("String", "GIT_SHA", "\"$localGitSha\"")
        buildConfigField("String", "AI_GATEWAY_BASE_URL", "\"$escapedAiGatewayBaseUrl\"")
    }

    // Release signing reads an untracked keystore.properties (storeFile/storePassword/
    // keyAlias/keyPassword). Absent the file — CI, fresh clones — release builds stay unsigned
    // rather than silently falling back to the debug key.
    val keystoreProps = rootProject.file("keystore.properties")
    if (keystoreProps.exists()) {
        val props = Properties().apply { keystoreProps.inputStream().use { load(it) } }
        signingConfigs {
            create("release") {
                storeFile = rootProject.file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfigs.findByName("release")?.let { signingConfig = it }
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
        viewBinding = true
        buildConfig = true
    }

    // The app switches locale at runtime and must package both bundled languages together.
    bundle {
        language {
            enableSplit = false
        }
    }

    lint {
        // Dependency upgrades are compatibility-tested Phase 4 work; availability is tracked by
        // Gradle/version review instead of making every older-but-supported pin a lint warning.
        disable += "GradleDependency"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.android.gms:play-services-nearby:19.3.0")
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20251224")
}
