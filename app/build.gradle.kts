plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// An ASCII-only path on the same drive works around JDK 17 test worker paths on Windows.
providers.gradleProperty("qingTiaoBuildDir").orNull?.let { layout.buildDirectory.set(file(it)) }

android {
    namespace = "com.kefanlee.hongguoqingtiao"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.kefanlee.hongguoqingtiao"
        minSdk = 24
        targetSdk = 34
        versionCode = 32
        versionName = "1.0.31"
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
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions.unitTests {
        isIncludeAndroidResources = true
        all {
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
            it.maxHeapSize = "1536m"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
