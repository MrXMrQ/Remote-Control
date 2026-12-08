plugins {
    alias(libs.plugins.rc.android.library)
}

dependencies {
    implementation(projects.core.protocol)
    api(libs.kotlinx.coroutines.android)
}
