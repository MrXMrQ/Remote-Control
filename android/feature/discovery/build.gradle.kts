plugins {
    alias(libs.plugins.rc.android.feature)
}

dependencies {
    implementation(projects.core.network)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
}
