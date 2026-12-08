import org.gradle.api.attributes.Bundling
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.util.Properties

plugins {
    id("com.android.application")
}

val localProps =
    Properties().apply {
        val f = rootProject.file("local.properties")
        if (f.exists()) {
            f.inputStream().use { load(it) }
        }
    }

val waveSdkAar =
    configurations.create("waveSdkAar") {
        isCanBeResolved = true
        isCanBeConsumed = false
        isTransitive = false
    }

val ktlint =
    configurations.create("ktlint") {
        isCanBeResolved = true
        isCanBeConsumed = false
    }

val waveSdkDir = layout.buildDirectory.dir("wvr_client")

val extractWaveSdk =
    tasks.register<Sync>("extractWaveSdk") {
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
        from(waveSdkAar.elements.map { files -> files.map { zipTree(it.asFile) } }) {
            include("include/**", "jni/**")
        }
        into(waveSdkDir)
    }

android {
    namespace = "org.dnpp.viveflowdesktop"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.dnpp.viveflowdesktop"
        minSdk = 28
        targetSdk = 28
        versionCode = 2
        versionName = "1.0.0"

        ndk {
            abiFilters += "arm64-v8a"
        }

        externalNativeBuild {
            cmake {
                arguments += "-DVR_SDK_ROOT=${waveSdkDir.get().asFile.absolutePath}"
                cppFlags += "-std=c++17"
            }
        }
    }

    signingConfigs {
        val ksPath =
            localProps.getProperty("release.storeFile")
                ?: System.getenv("VFD_KEYSTORE_FILE")
        if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
            create("releaseCustom") {
                storeFile = file(ksPath)
                storePassword = localProps.getProperty("release.storePassword")
                    ?: System.getenv("VFD_KEYSTORE_PASSWORD")
                keyAlias = localProps.getProperty("release.keyAlias")
                    ?: System.getenv("VFD_KEY_ALIAS")
                keyPassword = localProps.getProperty("release.keyPassword")
                    ?: System.getenv("VFD_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("releaseCustom")
                ?: signingConfigs.getByName("debug")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/jni/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkReleaseBuilds = true
        lintConfig = file("lint.xml")
    }
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation("com.htc.vr:wvr_client:5.6.0")
    waveSdkAar("com.htc.vr:wvr_client:5.6.0")

    testImplementation(kotlin("test-junit"))

    ktlint("com.pinterest.ktlint:ktlint-cli:1.5.0") {
        attributes {
            attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        }
    }
}

val ktlintCheck =
    tasks.register<JavaExec>("ktlintCheck") {
        group = "verification"
        description = "Checks Kotlin source & script formatting against .editorconfig."
        classpath = ktlint
        mainClass.set("com.pinterest.ktlint.Main")
        args(
            "--editorconfig=${rootProject.projectDir.parentFile.resolve(".editorconfig").absolutePath}",
            "src/**/*.kt",
            "*.kts",
            "../build.gradle.kts",
            "../settings.gradle.kts",
        )
    }

tasks.register<JavaExec>("ktlintFormat") {
    group = "formatting"
    description = "Formats Kotlin source & script files according to .editorconfig."
    classpath = ktlint
    mainClass.set("com.pinterest.ktlint.Main")
    jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
    args(
        "-F",
        "--editorconfig=${rootProject.projectDir.parentFile.resolve(".editorconfig").absolutePath}",
        "src/**/*.kt",
        "*.kts",
        "../build.gradle.kts",
        "../settings.gradle.kts",
    )
}

tasks.named("check") {
    dependsOn(ktlintCheck)
}

tasks.named("preBuild") {
    dependsOn(extractWaveSdk)
}
tasks.configureEach {
    if (name.startsWith("configureCMake")) {
        dependsOn(extractWaveSdk)
    }
}
