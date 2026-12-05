// Modified by Viktor Jurczenko, with assistance from Claude (Anthropic) via Claude Code.

import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
  alias(libs.plugins.androidApplication)
  alias(libs.plugins.kotlinCompose)
  alias(libs.plugins.ktfmt)
  alias(libs.plugins.sonar)
  alias(libs.plugins.gms)
  id("jacoco")
}

android {
  namespace = "com.github.se.amber"
  compileSdk = 37

  // Sign debug builds with the shared CI keystore (its SHA-1 is registered in Firebase).
  // If the file is absent (e.g. local builds), Gradle falls back to the default debug key.
  // Release builds use this keystore too, but only when the file is there (see buildTypes).
  signingConfigs {
    getByName("debug") {
      val ciKeystore = file("ci-debug.keystore")
      if (ciKeystore.exists()) {
        storeFile = ciKeystore
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
      }
    }
  }

  defaultConfig {
    applicationId = "com.github.se.amber"
    minSdk = 28
    targetSdk = 34
    versionCode = 1
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    // With the orchestrator below, each test runs in a fresh process with cleared app data, so no
    // state (Firebase instances, signed-in user, repositories) leaks from one test to the next.
    testInstrumentationRunnerArguments["clearPackageData"] = "true"
    // Lets the orchestrator collect each process's coverage file
    testInstrumentationRunnerArguments["useTestStorageService"] = "true"
    vectorDrawables { useSupportLibrary = true }

    // Google Maps key: MAPS_API_KEY in local.properties locally, the MAPS_API_KEY secret on CI.
    // Without one, the app still builds; the map just shows no tiles.
    val localProperties = Properties()
    rootProject
        .file("local.properties")
        .takeIf { it.exists() }
        ?.reader()
        ?.use(localProperties::load)
    val mapsApiKey =
        localProperties.getProperty("MAPS_API_KEY") ?: System.getenv("MAPS_API_KEY").orEmpty()
    manifestPlaceholders["mapsApiKey"] = mapsApiKey.ifBlank { "MISSING_MAPS_API_KEY" }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      proguardFiles(
          getDefaultProguardFile("proguard-android-optimize.txt"),
          "proguard-rules.pro",
      )
      // With the CI keystore, a release APK can be installed, and Google Sign-In works since that
      // key's SHA-1 is registered in Firebase. The Play Store would not accept an APK signed with
      // it, which is fine for the sprint releases. Without the file, release builds stay unsigned.
      if (file("ci-debug.keystore").exists()) {
        signingConfig = signingConfigs.getByName("debug")
      }
    }

    debug {
      enableUnitTestCoverage = true
      enableAndroidTestCoverage = true
    }
  }

  testCoverage { jacocoVersion = "0.8.16" }

  buildFeatures { compose = true }

  // Lists English and French in the app language settings on Android 13+.
  // English is the default locale, set in res/resources.properties.
  androidResources { generateLocaleConfig = true }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
      excludes += "META-INF/LICENSE.md"
      excludes += "META-INF/LICENSE-notice.md"
    }
  }

  testOptions {
    execution = "ANDROIDX_TEST_ORCHESTRATOR"
    unitTests {
      isIncludeAndroidResources = true
      isReturnDefaultValues = true
    }
  }

  // Robolectric needs to be run only in debug. But its tests are placed in the shared source set
  // (test)
  // The next lines transfers the src/test/* from shared to the testDebug one
  //
  // This prevents errors from occurring during unit tests
  sourceSets.getByName("testDebug") {
    val test = sourceSets.getByName("test")

    java.directories.clear()
    java.directories.addAll(test.java.directories)
    res.directories.clear()
    res.directories.addAll(test.res.directories)
    resources.directories.clear()
    resources.directories.addAll(test.resources.directories)
  }

  sourceSets.getByName("test") {
    java.directories.clear()
    res.directories.clear()
    resources.directories.clear()
  }
}

// With AGP 9+ the JVM target is set outside the Android block.
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

sonar {
  properties {
    property("sonar.projectKey", "Amber-Swent_amber")
    property("sonar.projectName", "Amber")
    property("sonar.organization", "amber-swent")
    property("sonar.host.url", "https://sonarcloud.io")
    // Comma-separated paths to the various directories containing the *.xml JUnit report files.
    // Each path may be absolute or relative to the project base directory.
    property(
        "sonar.junit.reportPaths",
        "${project.layout.buildDirectory.get()}/test-results/testDebugunitTest/",
    )
    // Paths to xml files with Android Lint issues. If the main flavor is changed, this file will
    // have to be changed too.
    property(
        "sonar.androidLint.reportPaths",
        "${project.layout.buildDirectory.get()}/reports/lint-results-debug.xml",
    )
    // Paths to JaCoCo XML coverage report files.
    property(
        "sonar.coverage.jacoco.xmlReportPaths",
        "${project.layout.buildDirectory.get()}/reports/jacoco/jacocoTestReport/jacocoTestReport.xml",
    )
  }
}

// When a library is used both by robolectric and connected tests, use this function
fun DependencyHandlerScope.globalTestImplementation(dep: Any) {
  androidTestImplementation(dep)
  testImplementation(dep)
}

dependencies {
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.appcompat)
  implementation(libs.googleid)
  implementation(libs.material)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(platform(libs.compose.bom))
  testImplementation(libs.junit)
  testImplementation(libs.mockk)
  androidTestImplementation(libs.mockkAndroid)
  globalTestImplementation(libs.androidx.junit)
  globalTestImplementation(libs.androidx.espresso.core)
  androidTestUtil(libs.androidx.test.orchestrator)
  androidTestUtil(libs.androidx.test.services)

  // ------------- Jetpack Compose ------------------
  val composeBom = platform(libs.compose.bom)
  implementation(composeBom)
  globalTestImplementation(composeBom)

  implementation(libs.compose.ui)
  implementation(libs.compose.ui.graphics)
  // Material Design 3
  implementation(libs.compose.material3)
  // Integration with activities
  implementation(libs.compose.activity)
  // Integration with ViewModels
  implementation(libs.compose.viewmodel)
  // Navigation
  implementation(libs.androidx.navigation.compose)
  // Android Studio Preview support
  implementation(libs.compose.preview)
  implementation(libs.compose.material.icons)
  debugImplementation(libs.compose.tooling)
  // UI Tests
  globalTestImplementation(libs.compose.test.junit)
  debugImplementation(libs.compose.test.manifest)
  androidTestImplementation(libs.androidx.navigation.testing)
  // Drives the system Photo Picker in the end-to-end tests
  androidTestImplementation(libs.androidx.uiautomator)

  // --------- Kaspresso test framework ----------
  globalTestImplementation(libs.kaspresso)
  globalTestImplementation(libs.kaspresso.compose)

  // ----------       Robolectric     ------------
  testImplementation(libs.robolectric)

  // ----------      Coroutines test    ----------
  testImplementation(libs.kotlinx.coroutines.test)

  // ----------          MockK        ------------
  testImplementation(libs.mockk)

  // ----------        Mockito        ------------
  testImplementation(libs.mockito.kotlin)

  // ----------          Coil         ------------
  // Decodes and displays local media files; the files themselves come from MediaFileCache.
  implementation(libs.coil.compose)
  implementation(libs.androidx.exifinterface)

  // ----------         Firebase      ------------
  implementation(platform(libs.firebase.bom))
  androidTestImplementation(platform(libs.firebase.bom))
  implementation(libs.firebase.firestore)
  implementation(libs.firebase.functions)
  implementation(libs.firebase.auth)
  implementation(libs.firebase.storage)
  // Task.await() for Firebase calls
  implementation(libs.kotlinx.coroutines.play.services)

  // ----------      Google Maps      ------------
  // The memories map; the key comes from manifestPlaceholders["mapsApiKey"]
  implementation(libs.maps.compose)
  // The user's live position on the memories map (FusedLocationUpdatesRepository)
  implementation(libs.play.services.location)

  // ----------       DataStore       ------------
  // Remembers which care circle is active on this device, per signed-in user.
  implementation(libs.androidx.datastore.preferences)

  // ----------      WorkManager      ------------
  // background sends of the media outbox
  implementation(libs.androidx.work.runtime.ktx)
  testImplementation(libs.androidx.work.testing)
}

// Kaspresso brings protobuf-lite 3.0.1 (through Kakao, espresso-contrib and the Accessibility Test
// Framework), which shadows the protobuf-javalite Firestore needs: the test APK then crashes on its
// first Firestore call (NoSuchMethodError). No test runs accessibility checks yet; enabling them
// may need another fix.
configurations
    .matching { it.name.contains("AndroidTest") }
    .configureEach { exclude(group = "com.google.protobuf", module = "protobuf-lite") }

tasks.withType<Test> {
  // FirebaseRouteRepositoryTest and FirebasePlaceSearchRepositoryTest read the functions' answers
  // and timeouts from functions/, so the tests run again when they change
  inputs.file(rootProject.file("functions/test/fixtures/walkingRoute.json"))
  inputs.file(rootProject.file("functions/src/walkingRoute.js"))
  inputs.file(rootProject.file("functions/test/fixtures/placeSearch.json"))
  inputs.file(rootProject.file("functions/src/placeSearch.js"))
  // Configure Jacoco for each tests
  configure<JacocoTaskExtension> {
    isIncludeNoLocationClasses = true
    excludes = listOf("jdk.internal.*")
  }
}

tasks.register("jacocoTestReport", JacocoReport::class) {
  mustRunAfter("testDebugUnitTest", "connectedDebugAndroidTest")

  reports {
    xml.required = true
    html.required = true
  }

  val fileFilter =
      listOf(
          "**/R.class",
          "**/R$*.class",
          "**/BuildConfig.*",
          "**/Manifest*.*",
          "**/*Test*.*",
          "android/**/*.*",
      )

  val debugKotlinClasses =
      tasks.named<KotlinCompile>("compileDebugKotlin").flatMap { it.destinationDirectory }

  val debugTree = debugKotlinClasses.map { directory ->
    fileTree(directory) { exclude(fileFilter) }
  }

  val mainSrc = "${project.layout.projectDirectory}/src/main/java"
  sourceDirectories.setFrom(files(mainSrc))
  classDirectories.setFrom(debugTree)
  executionData.setFrom(
      fileTree(project.layout.buildDirectory.get()) {
        include("outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec")
        // the orchestrator writes one file per test, named after it
        include("outputs/code_coverage/debugAndroidTest/connected/*/*.ec")
      }
  )
}
