import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

// Google Services plugin intentionally disabled — Family Screen has zero GMS/Play Store dependency.
// import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  // alias(libs.plugins.google.services)
}

// Pinned, checksum-verified TDLib Android distribution. Sources and JNI binaries are
// generated into build/ (never committed) from the reproducible upstream build release.
val tdlibArchiveSha256 = "2afded561d458183fe71de7a5cca37efda4e8f3e1b246ac6b62020729d20da8b"
val tdlibArchiveUrl = "https://github.com/codaki-apps/tdlib-android/releases/download/tdlib-1.8.70-c8828d5/tdlib-android-tdlib-1.8.70-c8828d5.zip"
val tdlibRoot = layout.buildDirectory.dir("generated/tdlib")
val prepareTdlib by tasks.registering {
  outputs.dir(tdlibRoot)
  doLast {
    val root = tdlibRoot.get().asFile
    val archive = layout.buildDirectory.file("tdlib-cache/tdlib-android.zip").get().asFile
    if (!archive.exists()) {
      archive.parentFile.mkdirs()
      val connection = URL(tdlibArchiveUrl).openConnection()
      connection.connectTimeout = 30_000
      connection.readTimeout = 120_000
      connection.getInputStream().use { input -> archive.outputStream().use { output -> input.copyTo(output) } }
    }
    val digest = MessageDigest.getInstance("SHA-256")
      .digest(archive.readBytes()).joinToString("") { "%02x".format(it) }
    check(digest == tdlibArchiveSha256) { "TDLib archive SHA-256 mismatch: $digest" }

    if (root.exists()) root.deleteRecursively()
    root.mkdirs()
    var extractedBytes = 0L
    ZipInputStream(archive.inputStream().buffered()).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        val target = File(root, entry.name).canonicalFile
        check(target.toPath().startsWith(root.canonicalFile.toPath())) { "Unsafe path in TDLib archive" }
        if (entry.isDirectory) target.mkdirs() else {
          target.parentFile.mkdirs()
          target.outputStream().buffered().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
              val count = zip.read(buffer)
              if (count < 0) break
              extractedBytes += count
              check(extractedBytes <= 300L * 1024L * 1024L) { "TDLib archive exceeds extraction limit" }
              output.write(buffer, 0, count)
            }
          }
        }
        zip.closeEntry()
      }
    }
    check(root.resolve("java/org/drinkless/tdlib/Client.java").isFile) { "TDLib Client.java missing" }
    check(root.resolve("java/org/drinkless/tdlib/TdApi.java").isFile) { "TDLib TdApi.java missing" }
    listOf("arm64-v8a", "armeabi-v7a", "x86_64").forEach { abi ->
      check(root.resolve("jniLibs/$abi/libtdjni.so").isFile) { "TDLib JNI binary missing for $abi" }
    }
  }
}

android {
  namespace = "com.example"
  compileSdk { version = release(37) { minorApiLevel = 0 } }

  defaultConfig {
    applicationId = "com.aistudio.familyscreen.tvkxmz"
    minSdk = 24
    targetSdk = 37
    // CI sets VERSION_CODE so every GitHub Release can update the previous one.
    val ciVersionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1
    versionCode = ciVersionCode
    versionName = "1.0.$ciVersionCode"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// TDLib Java API and native libraries are supplied by the checksum-verified prepare task.
android.sourceSets.getByName("main").java.srcDir(tdlibRoot.get().dir("java").asFile)
android.sourceSets.getByName("main").jniLibs.srcDir(tdlibRoot.get().dir("jniLibs").asFile)
tasks.named("preBuild").configure { dependsOn(prepareTdlib) }

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

// googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  // Firebase & Google Play Services intentionally excluded for Xiaomi TV China ROM (no GMS/FCM).
  // implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  // implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  // Uncomment to use Firestore:
  // implementation(libs.firebase.firestore)

  // Uncomment ALL FOUR of the following dependencies together to use Firebase Auth and Google
  // Sign-In via Credential Manager:
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.zxing.core)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
}
