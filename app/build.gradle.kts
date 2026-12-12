import java.nio.file.Files

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

val bundleModels = providers.gradleProperty("shiyi.bundleModels").map(String::toBoolean).getOrElse(false)
val modelAssets = layout.buildDirectory.dir("generated/model-assets")

/** 把 eval/local/models 里的模型硬链接成 assets/models/<名称>，避免再复制 2 GB。 */
val prepareModelAssets by tasks.registering {
    val sources = mapOf(
        "vocab.json" to "embedding_qdrant/vocab.json",
        "merges.txt" to "embedding_qdrant/merges.txt",
        "embedding.onnx" to "embedding_qdrant/onnx/model_quantized.onnx",
        "reranker.onnx" to "reranker/onnx/model_q4_yesno.onnx",
    )
    val root = rootProject.file("eval/local/models")
    val out = modelAssets.map { it.dir("models").asFile }
    sources.values.forEach { inputs.file(File(root, it)) }
    outputs.dir(out)
    doLast {
        val dir = out.get().apply { deleteRecursively(); mkdirs() }
        sources.forEach { (name, source) ->
            Files.createLink(File(dir, name).toPath(), File(root, source).toPath())
        }
    }
}

/** Robolectric 运行所需的 android-all（测试用 SDK 34，另需最高的 35）；升级 Robolectric 时同步改这里。 */
val robolectricRuntime: Configuration by configurations.creating { isTransitive = false }
val robolectricRuntimeDir = layout.buildDirectory.dir("robolectric-runtime")
val prepareRobolectricRuntime by tasks.registering(Sync::class) {
    from(robolectricRuntime)
    into(robolectricRuntimeDir)
    doLast { destinationDir.listFiles()?.forEach { println("robolectric runtime: ${it.name} ${it.length()}") } }
}

android {
    namespace = "party.biatch.shiyi"
    compileSdk = 36

    defaultConfig {
        applicationId = "party.biatch.shiyi"
        minSdk = 26
        targetSdk = 36
        versionCode = 8
        versionName = "0.4.2"
        // 只打 64 位 ARM，onnxruntime 原生库每种 ABI 约 15 MB
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // 设备端测试读同一份标准答案
    sourceSets["androidTest"].assets.srcDir("src/test/resources/local-models")

    // 带模型的完整安装包：./gradlew :app:assembleDebug -Pshiyi.bundleModels=true
    if (bundleModels) sourceSets["main"].assets.srcDir(modelAssets)
    // 模型必须不压缩存放，否则 2 GB 的资源解压读取很慢
    androidResources { noCompress += listOf("onnx", "json", "txt") }

    // CI 用 SHIYI_DEBUG_KEYSTORE 指定与已安装版本相同的 debug.keystore（口令和别名是 debug 默认值），
    // 不依赖 ~/.android 的位置；没设置时用本机默认的 debug 密钥
    signingConfigs {
        getByName("debug") {
            System.getenv("SHIYI_DEBUG_KEYSTORE")?.takeIf { it.isNotBlank() }?.let { storeFile = file(it) }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric 截图测试需要资源（字体）；record 模式直接写出 PNG
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("roborazzi.test.record", "true")
            // Robolectric 默认在测试时自己从 Maven Central 下载 android-all，CI 上常被限流（429）。
            // 改由 Gradle 下载（进 Gradle 缓存），测试离线读取。
            it.dependsOn(prepareRobolectricRuntime)
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", robolectricRuntimeDir.get().asFile.absolutePath)
        }
    }
}

if (bundleModels) tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { dependsOn(prepareModelAssets) }

// 单元测试在 JVM 上跑：换成桌面版 onnxruntime（同一套 Java API），Android 版不进测试运行时
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.30.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.30.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("org.robolectric:robolectric:4.14.1")
    robolectricRuntime("org.robolectric:android-all-instrumented:14-robolectric-10818077-i7")
    // 离线模式下 Robolectric 还会找它支持的最高 SDK（35）
    robolectricRuntime("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.39.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.39.0")
}
