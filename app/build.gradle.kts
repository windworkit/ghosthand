plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val buildNumber = (findProperty("buildNumber") as String?)?.toIntOrNull() ?: 1
val jellyTest = providers.gradleProperty("jellyTest").orNull == "true" ||
    providers.environmentVariable("GITHUB_REF_NAME").orNull == "feature/jelly-busters"
val pixelFlowTest = providers.gradleProperty("pixelFlowTest").orNull == "true" ||
    providers.environmentVariable("GITHUB_REF_NAME").orNull == "feature/pixel-flow"
val sideBySideTest = providers.gradleProperty("sideBySideTest").orNull == "true" ||
    providers.environmentVariable("GITHUB_REF_NAME").orNull == "feature/color-water-sort-3d"

android {
    namespace = "com.ghosthand.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ghosthand.app"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = "1.$buildNumber"
        manifestPlaceholders["ghostHandLabel"] = "@string/app_name"
        val gitSha = (project.findProperty("gitSha") as String?)?.take(7) ?: "dev"
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
    }
    buildTypes {
        debug {
            if (pixelFlowTest) {
                applicationIdSuffix = ".pixelflow"
                manifestPlaceholders["ghostHandLabel"] = "GhostHand Pixel Flow"
                // Android runs debuggable apps without its fast compiled code.
                isDebuggable = false
            } else if (jellyTest) {
                applicationIdSuffix = ".jellytest"
                manifestPlaceholders["ghostHandLabel"] = "GhostHand Jelly Test"
            } else if (sideBySideTest) {
                applicationIdSuffix = ".watersorttest"
                manifestPlaceholders["ghostHandLabel"] = "GhostHand Water Sort Test"
            }
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
        testOptions { unitTests.all { it.maxParallelForks = 2 } }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation(platform("androidx.compose:compose-bom:2024.09.02"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.2")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")

    testImplementation("junit:junit:4.13.2")
}
