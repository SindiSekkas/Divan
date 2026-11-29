plugins {
    id("com.android.application")
}

android {
    namespace = "app.divan"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "app.divan"
        minSdk = 28
        targetSdk = 37
        versionCode = 3
        versionName = "0.3.0"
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

dependencies {
    implementation(project(":openvpn"))
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}
