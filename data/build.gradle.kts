plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.google.devtools.ksp) // Voeg deze toe voor Room
}

import java.io.FileInputStream
import java.util.Properties

fun loadLocalProperty(key: String): String? {
    val localPropertiesFile = rootProject.file("local.properties")
    if (!localPropertiesFile.exists()) return null
    val properties = Properties()
    FileInputStream(localPropertiesFile).use { properties.load(it) }
    return properties.getProperty(key)?.takeIf { it.isNotBlank() }
}

android {
    namespace = "com.svantheemsche.appetijt.data"
    compileSdk = 34

    defaultConfig {
        minSdk = 24
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Grocery API key is configured in local.properties (groceryApiKey) or the
        // GROCERY_API_KEY environment variable. Empty by default so builds work without it.
        val groceryApiKey = (loadLocalProperty("groceryApiKey") ?: System.getenv("GROCERY_API_KEY") ?: "")
            .replace("\r", "")
            .replace("\n", "")
            .trim()
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        buildConfigField("String", "GROCERY_API_KEY", "\"$groceryApiKey\"")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = true
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.jvmArgs("-noverify")
            }
        }
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    // Core dependencies
    implementation(libs.kotlin.stdlib)
    implementation(project(":domain"))
    implementation(libs.gson)
    implementation(libs.androidx.security.crypto)
    
    // Room components
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    // Networking/Scraping utility
    implementation(libs.jsoup)
    api(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.timber)

    // Testing
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.mockk)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.truth)
    
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.turbine)
}
