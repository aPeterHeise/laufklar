import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "de.laufklar.app"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        applicationId = "de.laufklar.app"
        minSdk = 34
        targetSdk = 36
        versionCode = 23
        versionName = "0.1.22"
        val metadata = JsonSlurper().parse(rootProject.file("community-hosting/public/oauth-client.json")) as Map<*, *>
        buildConfigField("String", "OAUTH_SCOPE", JsonOutput.toJson(metadata["scope"] as String))
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}
dependencies {
    implementation(files("libs/vibemarket-0.5.1.jar"))
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    implementation("io.github.kikin81.atproto:oauth:10.6.1")
    implementation("io.github.kikin81.atproto:runtime:10.6.1")
    implementation("io.ktor:ktor-client-cio:3.6.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    constraints {
        // Indirect dependencies outside the Compose BOM that still resolve older releases.
        implementation("androidx.annotation:annotation:1.11.0")
        implementation("androidx.annotation:annotation-experimental:1.6.0")
        implementation("androidx.autofill:autofill:1.3.0")
        implementation("androidx.collection:collection:1.7.0")
        implementation("androidx.collection:collection-ktx:1.7.0")
        implementation("androidx.concurrent:concurrent-futures:1.3.0")
        implementation("androidx.core:core:1.19.1")
        implementation("androidx.core:core-ktx:1.19.1")
        implementation("androidx.customview:customview-poolingcontainer:1.1.0")
        implementation("androidx.graphics:graphics-shapes:1.1.0")
        implementation("androidx.navigationevent:navigationevent:1.2.0")
        implementation("androidx.navigationevent:navigationevent-compose:1.2.0")
        implementation("androidx.profileinstaller:profileinstaller:1.4.1")
        implementation("androidx.startup:startup-runtime:1.2.0")
        implementation("androidx.tracing:tracing:2.0.5")
        implementation("androidx.versionedparcelable:versionedparcelable:1.2.1")
        implementation("androidx.window:window:1.5.1")
        implementation("androidx.window:window-core:1.5.1")
        implementation("com.google.errorprone:error_prone_annotations:2.53.0")
        implementation("com.google.guava:guava:33.8.0-android")
        implementation("org.jetbrains:annotations:26.1.0")
        implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.13.0")
        implementation("org.jspecify:jspecify:1.0.1")

        androidTestImplementation("androidx.concurrent:concurrent-futures-ktx:1.3.0")
        androidTestImplementation("org.hamcrest:hamcrest-core:3.0")
        androidTestImplementation("org.hamcrest:hamcrest-library:3.0")
        testImplementation("org.hamcrest:hamcrest-core:3.0")
    }
}
