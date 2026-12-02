plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// A stable signing identity, supplied by CI. Without it every run generated a fresh
// debug key, so an update could not be installed over the previous APK.
val stableKeystore = System.getenv("KEYSTORE_PATH")

android {
    namespace = "com.wanzul.hermesagent"
    // Android 17 (API 37) and above only, by request: 37 is both the compile and
    // the minimum SDK, so nothing below Android 17 can install the APK.
    // Compose 1.13 requires the 37.1 minor level, so the SDK is pinned to it.
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.wanzul.hermesagent"
        minSdk = 37
        targetSdk = 37
        versionCode = 29
        versionName = "0.25.0"
    }

    signingConfigs {
        if (stableKeystore != null) {
            create("stable") {
                storeFile = file(stableKeystore)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName(if (stableKeystore != null) "stable" else "debug")
        }
        release {
            signingConfig = signingConfigs.findByName(if (stableKeystore != null) "stable" else "debug")
            // Compose ships a lot of unused runtime; R8 plus resource shrinking is
            // what brings the APK back near the size of the Views build.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        viewBinding = true
        compose = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    packaging {
        resources.excludes += setOf(
            "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            "META-INF/versions/9/module-info.class",
            "META-INF/versions/**/module-info.class",
            "META-INF/LICENSE*",
            "META-INF/NOTICE*"
        )
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.2")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.drawerlayout:drawerlayout:1.2.0")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.github.mwiede:jsch:2.28.8")
    // JSch's POM declares no dependencies: EdDSA (ssh-ed25519) needs Bouncy Castle
    // on the classpath, which Android does not ship under org.bouncycastle.
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    // Compose chat surface (clean-room rewrite of the reference app's look).
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
}