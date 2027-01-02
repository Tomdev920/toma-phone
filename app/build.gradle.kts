plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
}

android {
  namespace = "com.tamer.toma"
  compileSdk = 36
  buildToolsVersion = "36.0.0"

  defaultConfig {
    applicationId = "com.tamer.toma"
    minSdk = 30
    targetSdk = 36
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    versionCode = 116
    versionName = "0.31.0"
    resourceConfigurations += listOf("ar", "en")
    // أندرويد فقط: arm64 + armv7. مفيش x86 عشان حجم الـAPK.
    ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
  }

  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/keys/toma-phone.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = System.getenv("KEY_ALIAS") ?: "toma-phone"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
  }

  buildTypes {
    release {
      isDebuggable = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      isDebuggable = true
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  packaging {
    jniLibs { useLegacyPackaging = true }
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  lint { checkReleaseBuilds = false; abortOnError = false }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      isReturnDefaultValues = true
    }
  }
  dependenciesInfo { includeInApk = false }
}

// Print each JVM test result so CI logs carry the real test listing.
tasks.withType<Test>().configureEach {
  testLogging {
    events("passed", "failed", "skipped")
    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    showStandardStreams = false
  }
}

dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation("androidx.savedstate:savedstate-ktx:1.2.1")
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.okhttp)
  // OCR على الجهاز: PaddleOCR PP-OCRv5 (det + عربي) على ONNX Runtime
  implementation("com.microsoft.onnxruntime:onnxruntime-mobile:1.18.0")
  debugImplementation(libs.androidx.compose.ui.tooling.preview)
  testImplementation(libs.junit)
  testImplementation("org.robolectric:robolectric:4.16.1")
  testImplementation("androidx.test:core:1.6.1")
  testImplementation("androidx.compose.ui:ui-test-junit4")
  debugImplementation("androidx.compose.ui:ui-test-manifest")
  androidTestImplementation("androidx.test.ext:junit:1.2.1")
  androidTestImplementation("androidx.test:runner:1.6.2")
  androidTestImplementation("androidx.test:core:1.6.1")
}
