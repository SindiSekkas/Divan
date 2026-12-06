import groovy.json.JsonOutput
import java.util.Properties

plugins {
    id("com.android.application")
}

// Release signing: keystore.properties in the repo root (storeFile, storePassword, keyAlias, keyPassword), never committed.
// Without it the release APK comes out unsigned.
val keystore: File = rootProject.file("keystore.properties")

android {
    namespace = "app.divan"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "app.divan"
        minSdk = 28
        targetSdk = 37
        versionCode = 4
        versionName = "0.4.0"
        buildConfigField("String", "UPDATE_URL", "\"https://github.com/SindiSekkas/Divan/releases/latest/download/divan.json\"")
    }

    signingConfigs {
        if (keystore.exists()) create("release") {
            val p = Properties().apply { keystore.inputStream().use(::load) }
            storeFile = rootProject.file(p.getProperty("storeFile"))
            storePassword = p.getProperty("storePassword")
            keyAlias = p.getProperty("keyAlias")
            keyPassword = p.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            // Trying an update without a release: ./gradlew assembleDebug -PupdateUrl=http://localhost:8000/divan.json
            providers.gradleProperty("updateUrl").orNull?.let { buildConfigField("String", "UPDATE_URL", "\"$it\"") }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true // OpenVPN runs as an executable that must be unpacked on install
            excludes += setOf("**/libovpn3.so", "**/libosslspeedtest.so") // OpenVPN 3 and the speed test aren't used
        }
    }
}

// The release APK is divan_<versionName>.apk, with divan.json next to it: the update manifest the app reads at
// releases/latest/download/divan.json (Update.kt). Attach both to the GitHub release tagged v<versionName>.
// ponytail: only this version's changelog, so someone skipping versions sees the latest notes only.
val versionName = android.defaultConfig.versionName!!
androidComponents {
    onVariants(selector().withBuildType("release")) { v ->
        v.outputs.forEach { (it as com.android.build.api.variant.impl.VariantOutputImpl).outputFileName.set("divan_$versionName.apk") }
    }
}
tasks.matching { it.name == "assembleRelease" }.configureEach {
    doLast {
        val dir = layout.buildDirectory.dir("outputs/apk/release").get().asFile
        val manifest = mapOf(
            "versionCode" to android.defaultConfig.versionCode,
            "versionName" to versionName,
            "apk" to "https://github.com/SindiSekkas/Divan/releases/download/v$versionName/divan_$versionName.apk",
        ) + listOf("changelog", "changelog_ru").associateWith { file("$it.txt").readLines().filter(String::isNotBlank) } // one change per line
        File(dir, "divan.json").writeText(JsonOutput.prettyPrint(JsonOutput.toJson(manifest)))
        println("Update manifest: $dir/divan.json")
        if (!keystore.exists()) logger.warn("keystore.properties is missing: divan_$versionName.apk is unsigned")
    }
}

dependencies {
    implementation(project(":openvpn"))
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}
