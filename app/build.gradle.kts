import java.io.FileInputStream
import java.util.Properties
import groovy.json.JsonSlurper

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// long: 新接口统一使用已验收的完整身份；独立构建也携带相同配置，不能缺字段后回退随机身份。
val nativeProfileSource = providers.gradleProperty("hongguoApiProfile")
    .map { rootProject.file(it) }
    .orElse(layout.projectDirectory.file("config/native-api-profile.json").asFile)
val stagedNativeProfile = layout.buildDirectory.file("generated/nativeApiProfile/assets/native-api-profile.json")
val stageNativeApiProfile = tasks.register("stageNativeApiProfile") {
    inputs.file(nativeProfileSource)
    outputs.file(stagedNativeProfile)
    outputs.upToDateWhen { false }
    doLast {
        val target = stagedNativeProfile.get().asFile
        val source = nativeProfileSource.get()
        require(source.isFile) { "新版 API profile 文件不存在" }
        require(source.length() in 1..65536) { "新版 API profile 大小无效" }
        val raw = JsonSlurper().parse(source) as? Map<*, *> ?: error("新版 API profile 格式无效")
        require(raw.keys == setOf("schema", "device", "user_agent") && raw["schema"] == 1)
        val device = raw["device"] as? Map<*, *> ?: error("新版 API profile device 无效")
        val expected = ("klink_egdi iid device_id ac channel aid app_name version_code version_name " +
            "device_platform os ssmix device_type device_brand language os_api os_version manifest_version_code " +
            "resolution dpi update_version_code pv_player gender need_personal_recommend player_so_load " +
            "is_android_pad_screen host_abi rom_version compliance_status cdid dragon_device_type user_is_login")
            .split(' ').toSet()
        require(device.keys == expected && device.values.all { it is String && it.isNotBlank() })
        require(device["aid"] == "8662" && device["version_code"] == "74232" && device["version_name"] == "7.4.2.32")
        val userAgent = raw["user_agent"] as? String ?: error("新版 API profile UA 无效")
        require(userAgent.isNotBlank() && '\r' !in userAgent && '\n' !in userAgent)
        target.parentFile.mkdirs()
        target.writeBytes(source.readBytes())
    }
}

val keystoreProperties = Properties()
val keystorePropsFile = rootProject.file("keystore.properties")
val hasReleaseKeystore = keystorePropsFile.exists()
if (hasReleaseKeystore) {
    keystoreProperties.load(FileInputStream(keystorePropsFile))
}

android {
    namespace = "com.duanju.player"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.duanju.player"
        minSdk = 24
        targetSdk = 34
        versionCode = 24
        versionName = "0.1.38"
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    // long: ffmpeg 的 .so 占了包体大头。默认不压缩存储（安装快），但直连分发时
    // 压缩能省约 10MB（23MB -> 13MB）；代价是安装时解压到应用目录。
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    signingConfigs {
        create("release") {
            if (hasReleaseKeystore) {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseKeystore) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        // long: API 24/25 的播放密钥派生也使用 Base64，必须随包提供兼容实现。
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

android.sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/nativeApiProfile/assets"))
tasks.configureEach {
    if (name == "preBuild") dependsOn(stageNativeApiProfile)
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation("io.coil-kt:coil:2.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    implementation("com.arthenica:ffmpeg-kit-next:9.0.2")
    implementation("com.google.android.flexbox:flexbox:3.0.0")
    // 新版请求签名的 SM3 摘要；算法源码及来源声明见 THIRD_PARTY_NOTICES.md。
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")
}
