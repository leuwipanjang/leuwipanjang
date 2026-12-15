plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Version is derived from the release tag (vMAJOR.MINOR.PATCH).
// CI passes it via VERSION_TAG; local builds fall back to the latest git tag.
val versionTag: String = providers.environmentVariable("VERSION_TAG").orNull
    ?: runCatching {
        providers.exec {
            commandLine("git", "describe", "--tags", "--abbrev=0", "--match", "v*")
            isIgnoreExitValue = true
        }.standardOutput.asText.get().trim()
    }.getOrNull().orEmpty().ifBlank { "v0.0.1" }

val (versionMajor, versionMinor, versionPatch) = Regex("""^v?(\d+)\.(\d+)\.(\d+)""")
    .find(versionTag)?.destructured?.toList()?.map { it.toInt() }
    ?: error("Invalid version tag '$versionTag', expected vMAJOR.MINOR.PATCH")

require(versionMinor < 1000 && versionPatch < 1000) {
    "MINOR and PATCH must be < 1000 to keep versionCode monotonic ($versionTag)"
}

android {
    namespace = "id.biz.id.leuwipanjang"
    compileSdk = 36

    defaultConfig {
        applicationId = "id.biz.id.leuwipanjang"
        minSdk = 24
        targetSdk = 36
        // e.g. v1.7.2 -> versionCode 1007002, versionName "1.7.2"
        versionCode = versionMajor * 1_000_000 + versionMinor * 1_000 + versionPatch
        versionName = "$versionMajor.$versionMinor.$versionPatch"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("KEYSTORE_PATH") ?: "release.keystore"
            val keystorePassword = System.getenv("KEYSTORE_PASSWORD") ?: "leuwipanjang"
            val keyAlias = System.getenv("KEY_ALIAS") ?: "leuwipanjang"
            val keyPassword = System.getenv("KEY_PASSWORD") ?: "leuwipanjang"

            val keystoreFile = file(keystorePath)
            if (keystoreFile.exists()) {
                storeFile = keystoreFile
                storePassword = keystorePassword
                this.keyAlias = keyAlias
                this.keyPassword = keyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val releaseKeystore = file(System.getenv("KEYSTORE_PATH") ?: "release.keystore")
            if (releaseKeystore.exists()) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            isDebuggable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    buildFeatures {
        viewBinding = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/io.netty.versions.properties"
            excludes += "META-INF/versions/**"
            excludes += "META-INF/OSGI-INF/**"
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            excludes += "**/OSGI-INF/**"
            excludes += "META-INF/*.version"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // AndroidX & UI
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.coordinatorlayout:coordinatorlayout:1.2.0")
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation("androidx.fragment:fragment-ktx:1.8.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.cardview:cardview:1.0.0")

    // Lifecycle & Coroutines
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Modern JSch with Ed25519 & modern OpenSSH key format support
    implementation("com.github.mwiede:jsch:0.2.20")

    // Bouncy Castle for cryptography, Ed25519, OpenSSH and PEM parsing
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")

    // Markdown rendering in the file preview
    implementation("io.noties.markwon:core:4.6.2")

    // JSON serialization
    implementation("com.google.code.gson:gson:2.11.0")

    // Security & Encrypted Preferences
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // JVM unit tests (terminal emulator)
    testImplementation("junit:junit:4.13.2")
}
