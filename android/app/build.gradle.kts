plugins {
    alias(libs.plugins.rc.android.application)
    alias(libs.plugins.rc.android.compose)
}

android {
    defaultConfig {
        versionCode = 1
        versionName = "0.1.0"
    }
}

dependencies {
    implementation(projects.core.protocol)
    implementation(projects.core.network)
    implementation(projects.core.crypto)
    implementation(projects.core.data)
    implementation(projects.core.ui)
    implementation(projects.feature.discovery)
    implementation(projects.feature.keyboard)
    implementation(projects.feature.pairing)
    implementation(projects.feature.touchpad)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
}
