plugins {
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    buildFeatures { compose = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
    namespace = "com.yhchat.oldchat"
    compileSdk = 37
    compileSdkMinor = 1
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        isCoreLibraryDesugaringEnabled = true
    }
}

kotlin { jvmToolchain(21) }

dependencies {
    api(libs.androidx.paging.common)
    implementation("androidx.paging:paging-compose:${libs.versions.paging.get()}")
    implementation("androidx.paging:paging-runtime:${libs.versions.paging.get()}")
    implementation("dev.chrisbanes.haze:haze:1.6.10")
    implementation("com.airbnb.android:lottie-compose:6.7.1")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.coil.compose)
    implementation("io.coil-kt:coil-svg:${libs.versions.coil.get()}")
    implementation("io.coil-kt:coil-gif:${libs.versions.coil.get()}")
    implementation("androidx.compose.material:material-icons-extended")
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation("org.luaj:luaj-jse:3.0.1")
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.3.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.3.1")
    implementation("androidx.media3:media3-ui:1.3.1")
    implementation("androidx.media:media:1.7.0")
    implementation(libs.okhttp)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.bouncycastle:bcprov-jdk15to18:1.83")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("org.json:json:20240303")
}
