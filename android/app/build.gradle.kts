import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.protobuf)
}

// Messages, notifications and contacts for an admin. Off: this app does not have them, neither their switches nor their
// permissions. The code stays as the reference for an app of its own. The website has the same switch in core/features.js.
val personalData = false

// Only the version numbers are shared with the other parts, see proto/README.md.
val versions = Properties().apply {
    load(providers.fileContents(layout.projectDirectory.file("../../proto/version.properties")).asText.get().reader())
}
val release: String = versions.getProperty("release")
val (major, minor, patch) = release.split(".").map(String::toInt)
check(minor < 100 && patch < 100) { "versionCode has two digits each for minor and patch" }

android {
    namespace = "com.github.nikipo.ussoi"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.github.nikipo.ussoi"
        minSdk = 24
        targetSdk = 36
        versionCode = major * 10_000 + minor * 100 + patch
        versionName = release
        buildConfigField("int", "PROTOCOL_VERSION", versions.getProperty("protocol"))
        buildConfigField("boolean", "PERSONAL_DATA", "$personalData")
    }

    // Only .github/workflows/app.yml sets these. Android Studio asks for the key instead, and without a key
    // assembleRelease makes an unsigned APK.
    fun env(name: String) = providers.environmentVariable(name).orNull
    val releaseKey = env("ANDROID_KEYSTORE_FILE")?.let { keystore ->
        signingConfigs.create("release") {
            storeFile = file(keystore)
            storePassword = env("ANDROID_KEYSTORE_PASSWORD")
            keyAlias = env("ANDROID_KEY_ALIAS")
            keyPassword = env("ANDROID_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            signingConfig = releaseKey
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        buildConfig = true
        viewBinding = true
    }
    packaging {
        // Bouncy Castle's classes for newer Java versions and its texts; the app uses only the X-Wing part.
        resources.excludes += setOf("META-INF/versions/**", "org/bouncycastle/**")
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    sourceSets.getByName("main") {
        (this as ExtensionAware).extensions.configure<SourceDirectorySet>("proto") {
            srcDir("../../proto")
        }
    }
}

androidComponents {
    onVariants { variant ->
        if (personalData) variant.sources.manifests.addStaticManifestFile("src/personalData/AndroidManifest.xml")
    }
}

protobuf {
    protoc { artifact = "com.google.protobuf:protoc:${libs.versions.protobuf.get()}" }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins { create("java") { option("lite") } }
        }
    }
}

dependencies {
    implementation(libs.protobuf.javalite)
    implementation(libs.okhttp)
    implementation(libs.usb.serial)
    implementation(libs.webrtc)
    implementation(libs.material)
    implementation(libs.bouncycastle)
    implementation(libs.termux.terminal)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.lifecycle.livedata)
    implementation(libs.androidx.security.crypto)
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
}
