plugins {
    alias(libs.plugins.rc.android.library)
}

dependencies {
    api(projects.core.protocol)
    api(projects.core.crypto)
    api(projects.core.data)
    api(libs.kotlinx.coroutines.android)
}
