plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

android {
    namespace = "kr.forgewar.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "kr.forgewar.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 14
        versionName = "0.1.13"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    val useLocalEmulator = providers.gradleProperty("forgeEmulator").orNull == "true"
    val guildEndpoint = "https://jy7130.synology.me:8444"
    buildTypes {
        debug {
            val base = if (useLocalEmulator) "http://10.0.2.2:18765" else guildEndpoint
            manifestPlaceholders["allowCleartext"] = useLocalEmulator
            buildConfigField("String", "DEFAULT_SERVER", "\"$base\"")
        }
        release {
            isMinifyEnabled = false
            manifestPlaceholders["allowCleartext"] = false
            buildConfigField("String", "DEFAULT_SERVER", "\"$guildEndpoint\"")
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-korean:16.0.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
