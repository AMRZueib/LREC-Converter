plugins {
    id("com.android.application")
    id("com.google.devtools.ksp")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

val githubDistribution = providers.gradleProperty("lrecGithubDistribution").orNull == "true"
val fdroidDistribution = providers.gradleProperty("lrecFdroidDistribution").orNull == "true"
require(!(githubDistribution && fdroidDistribution)) { "Choose one Android distribution." }

android {
    namespace = "com.example.lrecconverter"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = when {
            githubDistribution -> "io.github.amrzueib.lrecconverter"
            fdroidDistribution -> "io.github.amrzueib.lrecconverter.fdroid"
            else -> "com.example.lrecconverter"
        }
        minSdk = 26
        targetSdk = 36
        // Uses the version code from pubspec.yaml. When using split APKs, 1000 * ABI_VERSION
        // is added automatically by Flutter. (https://developer.android.com/studio/build/configure-apk-splits#configure-APK-versions)
        // You can force using the value of versionCode by specifying the `-P force-version-code-ignoring-abi=true`
        // flag during build.
        versionCode = flutter.versionCode
        versionName = flutter.versionName
        testInstrumentationRunner =
            "com.example.lrecconverter.engine.encoding.EncodingInstrumentationRunner"

        externalNativeBuild {
            cmake {
                val lameSourceDir = providers.gradleProperty("LAME_SOURCE_DIR").orNull
                    ?: providers.environmentVariable("LAME_SOURCE_DIR").orNull
                    ?: rootProject.file("vendor/lame-3.100").invariantSeparatorsPath
                arguments("-DLAME_SOURCE_DIR=$lameSourceDir", "-DANDROID_STL=none")
                val mp3Encoder = providers.gradleProperty("LREC_MP3_ENCODER").orElse("lame").get()
                arguments("-DLREC_MP3_ENCODER=$mp3Encoder")
                if (mp3Encoder == "shine") {
                    val shineSourceDir = providers.gradleProperty("SHINE_SOURCE_DIR").orNull
                        ?: rootProject.file("vendor/shine-4.0.0").invariantSeparatorsPath
                    arguments("-DSHINE_SOURCE_DIR=${rootProject.file(shineSourceDir).invariantSeparatorsPath}")
                }
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            // Standalone local verification can build a bundle without a signing key.
            signingConfig = if (providers.gradleProperty("lrecUnsignedLocalBundle").orNull == "true") {
                null
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    if (githubDistribution) {
        sourceSets.getByName("release").manifest.srcFile("src/githubDistribution/AndroidManifest.xml")
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

ksp {
    arg("room.schemaLocation", file("schemas").path)
}

flutter {
    source = "../.."
}

dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation("androidx.room:room-runtime:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    testImplementation("junit:junit:4.13.2")
}
