import java.util.Properties

plugins {
    id("com.android.application")
}

// CameraHardwareTest is a separate install (dev.homedroid.cameratest). Never let that
// identity leak into a production/release artifact, even if -PcameraTest=true was left
// in a copied build command or IDE configuration.
val cameraTestEnabled = providers.gradleProperty("cameraTest").orNull == "true"
val releaseTaskRequested = gradle.startParameter.taskNames.any { task ->
    val name = task.substringAfterLast(':')
    name.contains("release", ignoreCase = true) || name in setOf("assemble", "build", "bundle")
}
if (cameraTestEnabled && releaseTaskRequested) {
    throw GradleException(
        "Refusing a CameraTest release build. Remove -PcameraTest=true; production package must be dev.homedroid."
    )
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

/**
 * Release signing key: from keystore.properties (see keystore.properties.example; never
 * committed) or, in CI, from HOMEDROID_KEYSTORE* environment variables. Without either,
 * release builds use the debug key, which is fine for local testing but can't update an
 * install signed with the real key.
 */
val releaseKey: Map<String, String>? = run {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) {
        val p = Properties().apply { file.inputStream().use(::load) }
        p.stringPropertyNames().associateWith { p.getProperty(it) }
    } else {
        System.getenv("HOMEDROID_KEYSTORE")?.let { path ->
            mapOf(
                "storeFile" to path,
                "storePassword" to System.getenv("HOMEDROID_KEYSTORE_PASSWORD").orEmpty(),
                "keyAlias" to System.getenv("HOMEDROID_KEY_ALIAS").orEmpty(),
                "keyPassword" to System.getenv("HOMEDROID_KEY_PASSWORD").orEmpty(),
            )
        }
    }
}

android {
    namespace = "dev.homedroid"
    compileSdk = 37

    defaultConfig {
        // Hardware checks can run beside the release install without replacing its data.
        applicationId = if (providers.gradleProperty("cameraTest").orNull == "true") "dev.homedroid.cameratest" else "dev.homedroid"
        minSdk = 26
        targetSdk = 36
        // Reserve ten Android version codes per release (1.3.0 = 13000, 0.9.9 = 9090).
        versionCode = 13000
        versionName = "1.3.0"
        testInstrumentationRunner = "dev.homedroid.CameraHardwareTest"
    }

    signingConfigs {
        releaseKey?.let { key ->
            create("release") {
                storeFile = file(key.getValue("storeFile"))
                storePassword = key.getValue("storePassword")
                keyAlias = key.getValue("keyAlias")
                keyPassword = key.getValue("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    // Build only for our ARM64 test and target devices.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = false
        }
    }

    packaging {
        jniLibs {
            // The daemons are executables disguised as lib*.so. They must be extracted to
            // nativeLibraryDir (the only exec-allowed location for targetSdk >= 29) and left unstripped.
            useLegacyPackaging = true
            keepDebugSymbols += "**/*.so"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
