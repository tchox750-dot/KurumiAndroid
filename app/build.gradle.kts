plugins {
id("com.android.application")
id("org.jetbrains.kotlin.android")
id("org.jetbrains.kotlin.plugin.compose")
}

android {
namespace = "com.kurumi.assistant"
compileSdk = 35

defaultConfig {  
    applicationId = "com.kurumi.assistant"  
    minSdk = 26  
    targetSdk = 35  
    versionCode = 7  
    versionName = "0.5.0"  
}  

buildFeatures { compose = true }  
compileOptions {  
    sourceCompatibility = JavaVersion.VERSION_17  
    targetCompatibility = JavaVersion.VERSION_17  
}  
kotlinOptions { jvmTarget = "17" }

}

dependencies {
implementation("com.squareup.okhttp3:okhttp:4.12.0")
implementation("com.google.mlkit:image-labeling:17.0.9")
implementation("androidx.camera:camera-view:1.4.2")
implementation("androidx.camera:camera-lifecycle:1.4.2")
implementation("androidx.camera:camera-camera2:1.4.2")
implementation("androidx.media3:media3-exoplayer:1.5.1")
implementation(platform("androidx.compose:compose-bom:2024.12.01"))
implementation("androidx.activity:activity-compose:1.10.0")
implementation("androidx.compose.ui:ui")
implementation("androidx.compose.ui:ui-tooling-preview")
implementation("androidx.compose.material3:material3")
implementation("androidx.compose.material:material-icons-extended")
implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
debugImplementation("androidx.compose.ui:ui-tooling")
}
