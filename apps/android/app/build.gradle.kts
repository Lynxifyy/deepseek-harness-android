import groovy.json.JsonSlurper

plugins {
    id("com.android.application")
}

/** Version of the workspace the shell ships with; the root package owns it. */
val workspaceVersion: String = (JsonSlurper().parse(file("../../../package.json")) as Map<*, *>)["version"] as String

android {
    namespace = "ai.deepseek.dsh.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "ai.deepseek.dsh.android"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = workspaceVersion
        resourceConfigurations += listOf("en", "zh")
        // A hosted DSH entry for the connect screen's Cloud button. Empty hides the button; set
        // DSH_CLOUD_URL at build time (for example in CI) to publish a cloud deployment.
        val cloudUrl = (System.getenv("DSH_CLOUD_URL") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
        buildConfigField("String", "CLOUD_URL", "\"$cloudUrl\"")
        ndk {
            // The bundled Host runtime ships for 64-bit ARM devices; x86_64 is included for
            // emulators and split APKs (override with -PdshAbis=x86_64,arm64-v8a).
            val abis = (findProperty("dshAbis") as String?)?.split(",")?.filter(String::isNotBlank) ?: listOf("arm64-v8a")
            abiFilters += abis
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // CI signs from the ANDROID_KEYSTORE_* environment when a key is present; local
            // builds stay unsigned so the debug keystore is never touched.
            val keystore = System.getenv("ANDROID_KEYSTORE_FILE")
            if (keystore != null && File(keystore).isFile) {
                signingConfig = signingConfigs.create("release") {
                    storeFile = File(keystore)
                    storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                    keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                    keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    androidResources {
        // The Host tree is already deflated; compressing it again only slows packaging.
        noCompress += "zip"
    }

    packaging {
        jniLibs {
            // The Host executes these files, so they must exist on disk after install.
            useLegacyPackaging = true
        }
    }

    lint {
        abortOnError = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
