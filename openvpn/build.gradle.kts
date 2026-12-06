// Thin library wrapper around OpenVPN for Android (vpn/ics-openvpn, GPLv2) so divan can carry its own VPN.
// Builds the "skeleton" (no UI) sources and the native OpenVPN straight from the submodule; nothing there is modified.
plugins {
    id("com.android.library")
}

val ics: File = rootProject.file("vpn/ics-openvpn/main")
val swig = listOf("/opt/homebrew/bin/swig", "/usr/local/bin/swig").firstOrNull { file(it).exists() } ?: "swig"

android {
    namespace = "de.blinkt.openvpn"
    compileSdk {
        version = release(37)
    }
    ndkVersion = "30.0.14904198"

    defaultConfig {
        minSdk = 26
        buildConfigField("boolean", "openvpn3", "false")
        buildConfigField("String", "FLAVOR", "\"skeleton\"") // the code checks for its no-UI build by this name
        // 32-bit ARM for most TVs, 64-bit for arm64-only boxes (and the emulator)
        ndk { abiFilters += setOf("armeabi-v7a", "arm64-v8a") }
        externalNativeBuild {
            cmake { arguments += "-DSWIG_EXECUTABLE=$swig" }
        }
    }
    buildFeatures {
        aidl = true
        buildConfig = true
    }
    externalNativeBuild {
        cmake { path = File(ics, "src/main/cpp/CMakeLists.txt") }
    }
    sourceSets {
        getByName("main") {
            manifest.srcFile("src/main/AndroidManifest.xml")
            java.directories.add("$ics/src/main/java")
            java.directories.add("$ics/src/skeleton/java")
            kotlin.directories.add("$ics/src/main/java") // AppCustomControl.kt lives among the Java sources
            aidl.directories.add("$ics/src/main/aidl")
            res.directories.add("$ics/src/main/res")
            res.directories.add("$ics/src/skeleton/res")
            assets.directories.add("$ics/src/main/assets")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// The Java side references the SWIG-generated OpenVPN 3 bindings even when only OpenVPN 2 is used.
abstract class GenerateSwigTask : Exec() {
    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty
}

androidComponents {
    onVariants(selector().all()) { variant ->
        val base = layout.buildDirectory.dir("generated/source/ovpn3swig/${variant.name}")
        val genDir = base.get().asFile.resolve("net/openvpn/ovpn3")
        val ovpn3 = "$ics/src/main/cpp/openvpn3"
        val task = tasks.register<GenerateSwigTask>("generateOpenVPN3Swig${variant.name.replaceFirstChar { it.uppercase() }}") {
            outputDir.set(base)
            doFirst { genDir.mkdirs() }
            commandLine(
                swig, "-outdir", genDir.absolutePath, "-outcurrentdir", "-c++", "-java",
                "-package", "net.openvpn.ovpn3", "-I$ovpn3/client", "-I$ovpn3/", "-DOPENVPN_PLATFORM_ANDROID",
                "-o", "$genDir/ovpncli_wrap.cxx", "-oh", "$genDir/ovpncli_wrap.h", "$ovpn3/client/ovpncli.i",
            )
            inputs.file("$ovpn3/client/ovpncli.i")
        }
        variant.sources.java?.addGeneratedSourceDirectory(task, GenerateSwigTask::outputDir)
    }
}

dependencies {
    implementation("androidx.annotation:annotation:1.10.0")
    implementation("androidx.core:core:1.19.0")
}
