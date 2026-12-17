plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
val webDirectory = project.file("../web")
val webAssets = layout.buildDirectory.dir("generated/reelerWebAssets")

val buildWeb by tasks.registering(Exec::class) {
    workingDir(webDirectory)
    inputs.files(webDirectory.resolve("package.json"), webDirectory.resolve("vite.config.js"),
        webDirectory.resolve("upstream-revision.txt"), webDirectory.resolve("index.html"))
    inputs.dir(webDirectory.resolve("src"))
    inputs.dir(webDirectory.resolve("scripts"))
    outputs.dir(webAssets)
    environment("REELER_WEB_OUT", webAssets.get().dir("web").asFile.absolutePath)
    commandLine("npm", "run", "build")
    doFirst {
        // Dependencies are build-time only. Fail instead of packaging stale assets.
        project.exec {
            workingDir(webDirectory)
            commandLine("npm", "install", "--no-audit", "--no-fund", "--package-lock=false")
        }
    }
}

val screenAssets = layout.buildDirectory.dir("generated/reelerScreenAssets")
val buildScreenServer by tasks.registering(Exec::class) {
    val script=project.file("../scripts/fetch-screen-server.sh")
    inputs.file(script)
    inputs.file(project.file("../third-party/scrcpy-LICENSE"))
    outputs.dir(screenAssets)
    commandLine("bash",script.absolutePath,screenAssets.get().asFile.absolutePath)
}
val nativeInput = layout.buildDirectory.dir("generated/reelerNativeInput")
val inputNdkVersion = "27.2.12479018"
val sdkLocation = androidComponents.sdkComponents.sdkDirectory
val buildInput by tasks.registering(Exec::class) {
    val source = project.file("../native")
    inputs.dir(source)
    inputs.property("ndkVersion", inputNdkVersion)
    outputs.dir(nativeInput)
    doFirst {
        val sdk = sdkLocation.get().asFile
        commandLine("bash", source.resolve("build.sh").absolutePath,
            sdk.resolve("ndk/$inputNdkVersion").absolutePath, nativeInput.get().asFile.absolutePath)
    }
}

val releaseSequence = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull()
val releaseRevision = providers.environmentVariable("GITHUB_SHA").orNull?.takeIf { it.matches(Regex("[a-f0-9]{40}")) } ?: "local"
val apkVersionCode = releaseSequence?.let { 1000 + it } ?: 5

android {
    buildFeatures.buildConfig = true
    ndkVersion = inputNdkVersion
    sourceSets.getByName("main").jniLibs.srcDir(nativeInput)
    packaging.jniLibs.useLegacyPackaging = true
    sourceSets.getByName("main").assets.srcDir(webAssets)
    sourceSets.getByName("main").assets.srcDir(screenAssets)
    namespace = "land.otter.reeler"
    compileSdk = 35
    defaultConfig {
        applicationId = "land.otter.reeler"
        minSdk = 28
        targetSdk = 34
        versionCode = apkVersionCode
        versionName = "0.5.0-dev."+ (releaseSequence?.toString() ?: "local")
        buildConfigField("String", "REVISION", "\"$releaseRevision\"")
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
tasks.named("preBuild") { dependsOn(buildWeb, buildInput, buildScreenServer) }

dependencies {
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("io.socket:socket.io-client:2.1.1") {
        exclude(group = "org.json", module = "json")
    }
    implementation("com.github.java-json-tools:json-patch:1.13")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
