import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 签名密钥不入库（beefloat.jks 与 keystore.properties 均被 .gitignore 排除）。
// 本地正式签名：把 beefloat.jks 放到 app/ 目录，并在项目根目录创建 keystore.properties：
//   storePassword=你的密码
//   keyAlias=beefloat
//   keyPassword=你的密码
// 二者任一缺失时自动回退默认 debug 签名，保证任何人 clone 后可直接构建。
val keystoreFile = file("beefloat.jks")
val keystorePropsFile = rootProject.file("keystore.properties")
val useCustomSigning = keystoreFile.exists() && keystorePropsFile.exists()

android {
    namespace = "com.beefloat.capture"
    compileSdk = 34
    buildToolsVersion = "34.0.0"

    defaultConfig {
        applicationId = "com.beefloat.capture"
        minSdk = 26
        targetSdk = 34
        versionCode = 36
        versionName = "1.36"
    }

    if (useCustomSigning) {
        val keystoreProps = Properties().apply {
            keystorePropsFile.inputStream().use { load(it) }
        }
        signingConfigs {
            create("floating") {
                storeFile = keystoreFile
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias", "beefloat")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildTypes {
        debug {
            if (useCustomSigning) {
                signingConfig = signingConfigs.getByName("floating")
            }
        }
        release {
            isMinifyEnabled = false
            if (useCustomSigning) {
                signingConfig = signingConfigs.getByName("floating")
            }
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
