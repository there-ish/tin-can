plugins {
    id("com.android.application")
}

// Cast receiver app ID: -PcastReceiverAppId=XXXX or gradle.properties. Defaults to the
// Default Media Receiver.
val castReceiverAppId: String =
    (project.findProperty("castReceiverAppId") as String?)?.trim()?.takeIf { it.isNotEmpty() }
        ?: "CC1AD845"

android {
    namespace = "com.mattgeorge.tincan"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.mattgeorge.tincan"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"

        buildConfigField("String", "CAST_RECEIVER_APP_ID", "\"$castReceiverAppId\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    testOptions {
        // android.util.Log etc. return defaults in JVM unit tests instead of throwing.
        unitTests.isReturnDefaultValues = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.google.android.gms:play-services-cast-framework:23.0.0")
    implementation("androidx.mediarouter:mediarouter:1.9.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.media:media:1.6.0") // MediaSessionCompat, VolumeProviderCompat
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // real org.json for JVM tests (Android's is a stub)
}
