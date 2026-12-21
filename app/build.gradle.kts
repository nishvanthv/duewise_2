import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.applet.odwurs"
    minSdk = 24
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    val rawApiBaseUrl = (System.getenv("DUEWISE_API_BASE_URL") ?: "https://api.duewise.app/")
      .trim()
      .let { if (it.endsWith("/")) it else "$it/" }
    buildConfigField("String", "DUEWISE_API_BASE_URL", "\"$rawApiBaseUrl\"")

    val rawGoogleWebClientId = (
      System.getenv("GOOGLE_WEB_CLIENT_ID")
        ?: System.getenv("GOOGLE_OAUTH_CLIENT_ID")
        ?: ""
      ).trim()
    buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$rawGoogleWebClientId\"")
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

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.addAll(
    listOf(
      "FIREBASE_APPCHECK_DEBUG_TOKEN",
      "ALLOW_LOCAL_UNVERIFIED_INTERNAL_CALLS",
      "APP_ENV",
      "APP_OAUTH_REDIRECT_URI",
      "BCRYPT_WORK_FACTOR",
      "CLOUD_SQL_CONNECTION_NAME",
      "DATABASE_PASSWORD",
      "DATABASE_POOL_MAX",
      "DATABASE_URL",
      "DATABASE_USER",
      "DUEWISE_API_BASE_URL",
      "GCP_KMS_KEY_ID",
      "GCP_KMS_KEY_RING",
      "GCP_KMS_LOCATION",
      "GCP_PROJECT_ID",
      "GCP_SECRET_PROJECT_ID",
      "GOOGLE_OAUTH_CLIENT_ID",
      "GOOGLE_OAUTH_CLIENT_SECRET",
      "GOOGLE_OAUTH_REDIRECT_URI",
      "GOOGLE_WEB_CLIENT_ID",
      "HISTORY_MAX_PAGES",
      "HISTORY_PAGE_SIZE",
      "INTERNAL_ALLOWED_SERVICE_ACCOUNTS",
      "INTERNAL_AUTH_AUDIENCE",
      "INTERNAL_OIDC_JWKS_URL",
      "JWT_ACCESS_TTL_SECONDS",
      "JWT_AUDIENCE",
      "JWT_ISSUER",
      "JWT_SECRET",
      "LOCAL_DEV_AES_KEY_BASE64",
      "LOG_LEVEL",
      "OAUTH_STATE_TTL_SECONDS",
      "PUBSUB_TOPIC_NAME",
      "PUBSUB_VERIFICATION_TOKEN",
      "RUN_DB_MIGRATIONS",
      "SERVER_HOST",
      "SYNC_BATCH_CONCURRENCY",
      "SYNC_MAX_PAGES_PER_QUERY",
      "SYNC_MIN_REQUEST_INTERVAL_MS",
      "SYNC_PAGE_SIZE",
      "SYNC_RETRY_BASE_SECONDS",
      "SYNC_RETRY_MAX_SECONDS",
      "WATCH_AUTO_REGISTER_ON_SYNC",
      "WATCH_BACKGROUND_RENEWAL_INTERVAL_MINUTES",
      "WATCH_RENEW_BEFORE_HOURS",
    )
  )
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(project(":shared:transaction-engine"))
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.browser)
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
  // implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  implementation(libs.firebase.messaging)
  // implementation(libs.firebase.ai)
  // Uncomment to use Firestore:
  // implementation(libs.firebase.firestore)

  // Uncomment to use Firebase Auth:
  // implementation(libs.firebase.auth)
<<<<<<< HEAD
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
=======
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services)
  implementation(libs.googleid)
  implementation(libs.play.services.auth)
>>>>>>> origin/main
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.sqlite.jdbc)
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
