plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

val generatedAssetsDir = layout.buildDirectory.dir("generated/onedragon-assets")
val repoRoot = rootProject.file("..")

android {
    namespace = "com.zzz.onedragon"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.zzz.onedragon"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20", "-O2", "-fvisibility=hidden")
                arguments += listOf("-DANDROID_STL=c++_static")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    sourceSets {
        getByName("main") {
            assets.srcDir(generatedAssetsDir)
        }
    }
}

chaquopy {
    defaultConfig {
        version = "3.14"
        val py314 = listOf("/opt/homebrew/bin/python3.14", "/usr/local/bin/python3.14")
            .firstOrNull { File(it).exists() } ?: "python3.14"
        buildPython(py314)
        pyc {
            src = false
        }
        extractPackages("numpy", "cv2", "onnxruntime", "zzz_od")
        pip {
            options("--find-links", file("wheelhouse").absolutePath)
            install("-r", "requirements.txt")
        }
    }
    sourceSets {
        getByName("main") {
            srcDir("../../src")
            exclude("one_dragon_qt/**", "zzz_od/gui/**", "**/__pycache__/**")
        }
    }
}

val buildDeviceServiceJar by tasks.registering(Exec::class) {
    dependsOn(":device-service:compileReleaseJavaWithJavac")
    val classesDir = project(":device-service").layout.buildDirectory.dir("intermediates/javac/release/compileReleaseJavaWithJavac/classes")
    val outJar = generatedAssetsDir.map { it.file("zzz-device-service.jar") }
    val sdkDir = android.sdkDirectory
    val d8Bin = File(sdkDir, "build-tools/${android.buildToolsVersion}/d8")
    val androidJar = File(sdkDir, "platforms/${android.compileSdkVersion}/android.jar")

    inputs.dir(classesDir)
    outputs.file(outJar)

    doFirst {
        val outFile = outJar.get().asFile
        outFile.parentFile.mkdirs()
        val classFiles = fileTree(classesDir.get().asFile) { include("**/*.class") }.files.map { it.absolutePath }
        commandLine(
            listOf(d8Bin.absolutePath, "--min-api", "29", "--lib", androidJar.absolutePath, "--output", outFile.absolutePath) + classFiles
        )
    }
}

val copyOneDragonResources by tasks.registering(Sync::class) {
    from(File(repoRoot, "assets")) {
        into("onedragon/assets")
    }
    from(File(repoRoot, "config")) {
        into("onedragon/config")
    }
    into(generatedAssetsDir)
    preserve {
        include("zzz-device-service.jar")
    }
}

tasks.named("preBuild") {
    dependsOn(buildDeviceServiceJar, copyOneDragonResources)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    compileOnly("de.robv.android.xposed:api:82")
}
