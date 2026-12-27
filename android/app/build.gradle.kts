plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// Số build lấy từ `-PversionCode=…` hoặc biến DAYHOC_VERSION_CODE; 2100000000 là trần của Google Play.
val appVersionCode = (
    providers.gradleProperty("versionCode").orNull
        ?: providers.environmentVariable("DAYHOC_VERSION_CODE").orNull
        ?: "2"
    ).let { raw ->
        raw.toIntOrNull()?.takeIf { it in 1..2_100_000_000 }
            ?: throw GradleException("versionCode phải là số nguyên từ 1 đến 2100000000, đang nhận \"$raw\".")
    }

// Khóa ký bản phát hành chỉ đến từ biến môi trường. Thiếu cả bốn: ra bản không ký. Thiếu một phần: dừng build.
val signingEnv = listOf(
    "DAYHOC_KEYSTORE_PATH",
    "DAYHOC_KEYSTORE_PASSWORD",
    "DAYHOC_KEY_ALIAS",
    "DAYHOC_KEY_PASSWORD",
).associateWith { providers.environmentVariable(it).orNull?.takeIf(String::isNotBlank) }
val missingSigningEnv = signingEnv.filterValues { it == null }.keys
val hasReleaseSigning = missingSigningEnv.isEmpty()
if (!hasReleaseSigning && missingSigningEnv.size < signingEnv.size) {
    throw GradleException("Thiếu biến ký bản phát hành: ${missingSigningEnv.joinToString()}. Đặt đủ bốn biến hoặc bỏ cả bốn.")
}

android {
    namespace = "vn.dayhoc.app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "vn.dayhoc.app"
        minSdk {
            version = release(28)
        }
        targetSdk {
            version = release(37)
        }
        versionCode = appVersionCode
        versionName = "1.0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    flavorDimensions += "env"
    productFlavors {
        create("development") {
            dimension = "env"
            applicationIdSuffix = ".dev"
            // 10.0.2.2 = máy chạy backend, nhìn từ emulator Android. Máy thật: `adb reverse tcp:3000 tcp:3000`
            // rồi build với `-PapiUrl=http://localhost:3000/v1`.
            val apiUrl = project.findProperty("apiUrl") ?: "http://10.0.2.2:3000/v1"
            buildConfigField("String", "API_URL", "\"$apiUrl\"")
            buildConfigField("boolean", "HTTP_LOGGING", "true")
            // Web client ID của Google (khớp GOOGLE_CLIENT_IDS backend) để lấy id_token gửi lên /auth/sso/google.
            buildConfigField(
                "String",
                "GOOGLE_WEB_CLIENT_ID",
                "\"305225338991-7vf98anmjogm9jksgd9kdije4ah8ncgk.apps.googleusercontent.com\"",
            )
        }
        create("staging") {
            dimension = "env"
            applicationIdSuffix = ".stg"
            buildConfigField("String", "API_URL", "\"https://api-staging.dayhoc.app/v1\"")
            buildConfigField("boolean", "HTTP_LOGGING", "false")
            buildConfigField(
                "String",
                "GOOGLE_WEB_CLIENT_ID",
                "\"753323722874-khh3u3aobf813cib4l2m6bvotebld0q7.apps.googleusercontent.com\"",
            )
        }
        create("production") {
            dimension = "env"
            buildConfigField("String", "API_URL", "\"https://api.dayhoc.app/v1\"")
            buildConfigField("boolean", "HTTP_LOGGING", "false")
            buildConfigField(
                "String",
                "GOOGLE_WEB_CLIENT_ID",
                "\"432762025168-e2lo4mengjqb64e8bc2sdoat1vbqpdl8.apps.googleusercontent.com\"",
            )
        }
    }

    if (hasReleaseSigning) {
        signingConfigs.create("release") {
            storeFile = file(signingEnv.getValue("DAYHOC_KEYSTORE_PATH")!!)
            storePassword = signingEnv.getValue("DAYHOC_KEYSTORE_PASSWORD")
            keyAlias = signingEnv.getValue("DAYHOC_KEY_ALIAS")
            keyPassword = signingEnv.getValue("DAYHOC_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            // Không có khóa thì null: bản phát hành không ký.
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Schema Room đã xuất, cho MigrationTestHelper (test migration chạy ở instrumentation).
    sourceSets.getByName("androidTest").assets.directories.add("$projectDir/schemas")

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.sqlite)
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.firebase.crashlytics)
    implementation(libs.zxing.core)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation(libs.junit)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.okhttp.mockwebserver)
}

// CI không có google-services.json (file bí mật theo môi trường): thiếu cả ba thì không áp plugin, push và Crashlytics tự tắt lúc chạy.
// shortcut: có một số flavor có file, flavor thiếu file sẽ lỗi build ở plugin; đủ file khi build bản phát hành.
if (listOf("development", "staging", "production").any { file("src/$it/google-services.json").exists() }) {
    apply(plugin = libs.plugins.google.services.get().pluginId)
    // Kèm việc tải mapping R8 của bản release lên Firebase khi assemble hoặc bundle.
    apply(plugin = libs.plugins.firebase.crashlytics.get().pluginId)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
