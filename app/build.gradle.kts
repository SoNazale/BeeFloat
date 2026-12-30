import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ── 签名配置（优先级从高到低）──
// 1. CI：GitHub Actions 解码 Secrets 生成 app/beefloat.jks，密码通过环境变量 KEYSTORE_PWD 注入
// 2. 本地：app/beefloat.jks + 根目录 keystore.properties（storePassword / keyAlias / keyPassword）
// 3. 二者均缺失：自动回退默认 debug 签名，任何人 clone 后可直接构建
val keystoreFile = file("beefloat.jks")
val keystorePropsFile = rootProject.file("keystore.properties")
val envStorePwd = System.getenv("KEYSTORE_PWD")?.takeIf { it.isNotBlank() }

// 签名三元组：alias / storePassword / keyPassword；null 表示无密钥、回退 debug 签名
val signing: Triple<String, String, String>? = when {
    keystoreFile.exists() && envStorePwd != null -> Triple(
        // CI：Secrets 注入
        System.getenv("KEYSTORE_ALIAS") ?: "beefloat",
        envStorePwd,
        System.getenv("KEYSTORE_KEY_PWD")?.takeIf { it.isNotBlank() } ?: envStorePwd
    )
    keystoreFile.exists() && keystorePropsFile.exists() -> {
        // 本地：keystore.properties 注入
        val props = Properties().apply { keystorePropsFile.inputStream().use { load(it) } }
        Triple(
            props.getProperty("keyAlias", "beefloat"),
            props.getProperty("storePassword"),
            props.getProperty("keyPassword", props.getProperty("storePassword"))
        )
    }
    else -> null
}
val useCustomSigning = signing != null

android {
    namespace = "com.beefloat.capture"
    compileSdk = 34
    buildToolsVersion = "34.0.0"

    defaultConfig {
        applicationId = "com.beefloat.capture"
        minSdk = 26
        targetSdk = 34
        versionCode = 45
        versionName = "1.45"
    }

    if (signing != null) {
        signingConfigs {
            create("floating") {
                storeFile = keystoreFile
                keyAlias = signing.first
                storePassword = signing.second
                keyPassword = signing.third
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
