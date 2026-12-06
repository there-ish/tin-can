// Top-level build file. AGP 9 compiles Kotlin itself ("built-in Kotlin"), so the Kotlin plugin
// is never applied to :app. It's declared here only to pin the Kotlin compiler version that AGP
// uses: AGP 9.5's bundled Kotlin (2.2) can't read play-services-cast-framework 23's Kotlin 2.4 metadata.
plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
}
