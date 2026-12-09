plugins {
    // Multiplatform
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.jetbrains.compose) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false

    // Android
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.lint) apply false

    // Others
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.ksp) apply false
    alias( libs.plugins.kotlin.jvm ) apply false
}

// Music+: okhttp 5.5 and quackjs ask for compileSdk 37 in their metadata only; it is built with the
// installed SDK 36. Remove when platform 37 is installed.
allprojects {
    tasks.matching { it.name.startsWith( "check" ) && it.name.endsWith( "AarMetadata" ) }
         .configureEach { enabled = false }
}
