plugins {
    alias(libs.plugins.rc.android.library)
}

dependencies {
    // X25519 for CPace; Android has no X25519 KeyAgreement before API 31
    implementation(libs.bouncycastle.prov)
}
