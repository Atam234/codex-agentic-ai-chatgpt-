plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Set by scripts/build-apk.sh so the APK can be updated in place later.
val keystore = System.getenv("CODEXMOBILE_KEYSTORE")

android {
    namespace = "dev.codexmobile"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.codexmobile"
        minSdk = 28
        targetSdk = 33
        versionCode = 6
        versionName = "1.4.1"
    }
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = System.getenv("CODEXMOBILE_KEYSTORE_PASSWORD")
            keyAlias = "codexmobile"
            keyPassword = System.getenv("CODEXMOBILE_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName(if (keystore != null) "release" else "debug")
        }
    }
    splits {
        abi {
            isEnable = true
            reset()
            // Only the ABIs that scripts/build-native.sh has produced.
            include(*(file("../native/out").list()?.sorted()?.toTypedArray() ?: arrayOf("arm64-v8a")))
        }
    }
    sourceSets["main"].jniLibs.srcDir("../native/out")
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("repoAssets"))
    // The "libraries" are programs the app executes, so they must be extracted.
    packaging.jniLibs.useLegacyPackaging = true
    packaging.jniLibs.keepDebugSymbols += "**/*.so"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    lint.checkReleaseBuilds = false
}

kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.json:json:20250517")
}

// Prompts, skills and licences come straight from the six repositories.
val repoAssets by tasks.registering(Exec::class) {
    val out = layout.buildDirectory.dir("repoAssets")
    inputs.file("../scripts/collect-assets.py")
    outputs.dir(out)
    outputs.upToDateWhen { false }
    commandLine("python3", file("../scripts/collect-assets.py").path, out.get().asFile.path)
}
tasks.named("preBuild") { dependsOn(repoAssets) }
