import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// HyperMagic Clear: a small, separate AR viewer for phones with little memory. No native code, no
// installing or patching of other apps, no access to all files; see docs/CLEAR.md.
// Signed with the repository's shared key like the other apps here, so an update installs over an
// older copy. Google Play needs a private key: put clear.storeFile and clear.password (alias
// "clear") in local.properties, which is never in the repository.
val signing = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "com.hypermagic.clear"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hypermagic.clear"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "1.1.0"
    }

    signingConfigs {
        create("release") {
            val path = signing.getProperty("clear.storeFile")
            storeFile = if (path != null) file(path) else rootProject.file("keystore/hyperxr-debug.jks")
            storePassword = signing.getProperty("clear.password") ?: "android"
            keyAlias = if (path != null) "clear" else "androiddebugkey"
            keyPassword = storePassword
        }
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

    // find.js: the script that finds a button by its name, the same as in the full app
    sourceSets["main"].assets.srcDir(rootProject.file("app/src/main/assets/pageext"))
    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    testImplementation(libs.junit)
}
