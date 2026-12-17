plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "land.otter.reeler"
    compileSdk = 35
    defaultConfig {
        applicationId = "land.otter.reeler"
        minSdk = 28
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0-dev"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        // Preserve third-party license and attribution text when several JARs
        // provide the same resource path. Never discard executable resources.
        resources.excludes.removeAll { pattern ->
            val name = pattern.removePrefix("/").removePrefix("META-INF/")
            name in setOf("LICENSE", "LICENSE.txt", "NOTICE", "NOTICE.txt", "DEPENDENCIES")
        }
        resources.merges += setOf(
            "META-INF/ASL-2.0.txt",
            "META-INF/LGPL-3.0.txt",
            "META-INF/LICENSE*",
            "META-INF/NOTICE*",
            "META-INF/DEPENDENCIES",
            "META-INF/COPYING*"
        )
    }
}
dependencies {
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("io.socket:socket.io-client:2.1.1") {
        exclude(group = "org.json", module = "json")
    }
    implementation("com.github.java-json-tools:json-patch:1.13")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
