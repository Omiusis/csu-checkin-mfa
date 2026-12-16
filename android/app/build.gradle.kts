plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "cn.edu.csu.checkin"
    compileSdk = 34

    defaultConfig {
        applicationId = "cn.edu.csu.checkin"
        minSdk = 26
        targetSdk = 34
        versionCode = 41
        versionName = "1.15.6"
    }

    buildTypes {
        release {
            // Material/AppCompat 让包体涨到 5 MB，开 R8 压回 2 MB 以内；
            // proguard-rules.pro 里对本应用包整体保底，Worker/Tile/Receiver 不会被裁掉。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 个人使用：release 用 debug 签名，方便覆盖安装、也能自己续签
            signingConfig = signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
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
        viewBinding = true
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // Material 3 + AppCompat：界面按 Google 原生（Material You）规范重做
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.google.android.material:material:1.12.0")
    testImplementation("junit:junit:4.13.2")
    // Robolectric：在 JVM 里真实 inflate 布局 + 跑 onDraw，用来在发版前抓"首帧崩溃"
    testImplementation("org.robolectric:robolectric:4.12.2")
    testImplementation("androidx.test:core:1.5.0")
}


// Robolectric：本地沙箱可用 ROBOLECTRIC_OFFLINE_DIR 指向已下载的 android-all；
// GitHub Actions 不设置该变量时让 Gradle 正常联网解析依赖。
tasks.withType<Test>().configureEach {
    val offlineDir = System.getenv("ROBOLECTRIC_OFFLINE_DIR")
    if (!offlineDir.isNullOrBlank()) {
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", offlineDir)
    }
    maxHeapSize = "2g"
}
