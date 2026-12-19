plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.tgclient.callsmanifest"
    compileSdk = 36
    defaultConfig {
        minSdk = 31
    }
}
