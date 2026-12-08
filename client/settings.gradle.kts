import java.io.File
import java.util.Properties

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

val localProps =
    Properties().apply {
        val f = file("local.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }

val bundledWaveRepo = file("../third_party/wave_sdk/repo")
val waveSdkRepoPath =
    localProps.getProperty("wave.sdk.repo")?.takeIf { it.isNotBlank() }
        ?: System.getenv("WAVE_SDK_REPO")?.takeIf { it.isNotBlank() }
        ?: bundledWaveRepo.takeIf { it.isDirectory }?.absolutePath
        ?: throw GradleException(
            """
            HTC Wave Native SDK 5.6.0 local Maven repository not configured.
            Download the Wave Native SDK (5.6.0) from HTC Developer Portal and configure either:
              1. client/local.properties:  wave.sdk.repo=/path/to/wave_5.6.0_native/repo
              2. Environment variable:     export WAVE_SDK_REPO=/path/to/wave_5.6.0_native/repo
              3. Local directory:          third_party/wave_sdk/repo/
            See docs/setup.md for details.
            """.trimIndent(),
        )

val waveSdkRepoDir = File(waveSdkRepoPath)
if (!waveSdkRepoDir.isDirectory) {
    throw GradleException(
        "Configured Wave Native SDK repository directory does not exist: $waveSdkRepoPath\n" +
            "Check wave.sdk.repo in client/local.properties or WAVE_SDK_REPO (see docs/setup.md).",
    )
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven {
            url = waveSdkRepoDir.toURI()
        }
    }
}

rootProject.name = "vive-flow-virtual-desktop"
include(":app")
