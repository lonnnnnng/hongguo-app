import java.io.FileInputStream
import java.util.Properties
import java.security.MessageDigest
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

val verifyBvc2Library = tasks.register("verifyBvc2Library") {
    val manifest = rootProject.file("libs/bvc2/build-manifest.json")
    val library = rootProject.file("libs/bvc2/arm64-v8a/libhongguo_bvc2.so")
    val bridge = rootProject.file("app/src/main/cpp/bvc2_jni.cpp")
    val surface = rootProject.file("app/src/main/cpp/bvc2_surface.h")
    inputs.files(manifest, library, bridge, surface)
    inputs.files(rootProject.fileTree("app/src/main/cpp"), rootProject.fileTree("tools/native") {
        include("*.py", "patches/*.patch")
    })
    doLast {
        val expected = JsonSlurper().parse(manifest) as Map<*, *>
        fun hash(file: File) = MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        // long: 修改 JNI 后必须重建对应二进制，防止源码与随包解码器发生漂移。
        check(hash(library) == expected["sha256"] && hash(bridge) == expected["jniSha256"] && hash(surface) == expected["surfaceSha256"]) {
            "ByteVC2 产物与源码不匹配，请运行 python3 tools/native/build_bvc2.py"
        }
        val sourceHashes = expected["sourceSha256"] as? Map<*, *> ?: error("原生媒体库缺少源码清单，请重建")
        sourceHashes.forEach { (path, digest) ->
            check(hash(rootProject.file(path.toString())) == digest) { "原生媒体源码已变化：$path，请重建媒体库" }
        }
    }
}

val keystoreProperties = Properties()
val keystorePropsFile = rootProject.file(providers.gradleProperty("hongguoSigningProperties").orElse("keystore.properties").get())
val hasReleaseKeystore = keystorePropsFile.exists()
if (hasReleaseKeystore) {
    keystoreProperties.load(FileInputStream(keystorePropsFile))
}
val verifyReleaseSigning = tasks.register("verifyReleaseSigning") {
    doLast {
        // long: 缺正式材料必须中止发布构建，不能生成看似成功却无法覆盖升级的 Debug 签名 APK。
        check(hasReleaseKeystore) { "正式签名配置缺失；测试请使用 assembleDebug" }
        check(listOf("storeFile", "storePassword", "keyAlias", "keyPassword").all {
            !keystoreProperties.getProperty(it).isNullOrBlank()
        }) { "正式签名配置不完整" }
        check(rootProject.file(keystoreProperties.getProperty("storeFile")).isFile) { "正式签名文件不存在" }
    }
}

android {
    namespace = "com.duanju.player"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.duanju.player"
        minSdk = 24
        targetSdk = 34
        versionCode = 29
        versionName = "0.1.43"
        // long: 迁移验收期间保留编译时对照入口，默认走原生媒体链路，避免静默失败回退掩盖问题。
        buildConfigField("boolean", "LIBREMPEG_MEDIA", providers.gradleProperty("hongguoNativeMedia").orElse("true").get())
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    // long: BVC2 原生库压缩存储，减少手动分发的 APK 大小；安装时由系统解压。
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    signingConfigs {
        create("release") {
            if (hasReleaseKeystore) {
                storeFile = keystoreProperties.getProperty("storeFile")?.takeIf { it.isNotBlank() }?.let { rootProject.file(it) }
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
            signingConfig = signingConfigs.getByName("release")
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
// long: ByteVC2 静态封装所需解码组件，普通构建直接使用固定来源的 arm64 产物。
android.sourceSets.getByName("main").jniLibs.srcDir(rootProject.file("libs/bvc2"))
tasks.configureEach {
    if (name == "preBuild") dependsOn(stageNativeApiProfile, verifyBvc2Library)
    if (name == "preReleaseBuild") dependsOn(verifyReleaseSigning)
}

dependencies {
    // long: 固定版 MP4 提取器保留上游空值注解，避免为编译移除源码约束。
    compileOnly("org.checkerframework:checker-qual:3.13.0")
    compileOnly("com.google.code.findbugs:jsr305:3.0.2")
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
    implementation("com.google.android.flexbox:flexbox:3.0.0")
    // 新版请求签名的 SM3 摘要；算法源码及来源声明见 THIRD_PARTY_NOTICES.md。
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")
}
