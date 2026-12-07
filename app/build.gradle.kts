plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Every GitHub build gets a higher version number.
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "com.amalsathi.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.amalsathi.app"
        minSdk = 24
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.$buildNumber"
    }

    // On GitHub the signing key is created once and kept in the Actions cache (never in the code),
    // so every new build can update the installed app. Local builds use the debug key.
    val ciKeystore = System.getenv("AMAL_KEYSTORE")
    signingConfigs {
        if (ciKeystore != null) {
            create("ci") {
                storeFile = file(ciKeystore)
                storePassword = System.getenv("AMAL_KS_PASS")
                keyAlias = "amal"
                keyPassword = System.getenv("AMAL_KS_PASS")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = if (ciKeystore != null) signingConfigs.getByName("ci") else signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
