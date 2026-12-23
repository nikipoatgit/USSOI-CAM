plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.protobuf)
}

android {
    namespace = "com.github.nikipo.ussoi"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.github.nikipo.ussoi"
        minSdk = 24
        targetSdk = 36
        versionCode = 30000
        versionName = "3.0.0"
    }

    buildTypes {
        release {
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
