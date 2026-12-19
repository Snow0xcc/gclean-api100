plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.parcelize")
}

android {
    // 资源/R 与 上游 源码对齐（applicationId 保持 LSPosed 模块规范包名）
    namespace = "dev.gclean.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.harrysuta.gclean"
        minSdk = 29
        targetSdk = 36
        versionCode = 2
        versionName = "1.1.0"
        // 只保留需要的 CPU ABI：本模块无自研 native，唯一的 .so 来自 androidx
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        // 只保留需要的语言：上游 UI 基座带来的 40+ 语言资源是 resources.arsc 体积大头。
        // 注意必须写 BCP-47 完整代码（zh-rCN / zh-rTW / zh-rHK）——
        // 写 "zh" 不会匹配 values-zh-rCN，会把中文资源整个丢掉（实测 UI 回落英文）。
        @Suppress("DEPRECATION")
        resourceConfigurations += listOf("zh-rCN", "zh-rTW", "zh-rHK", "en")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        create("release") {
            val signingFile = rootProject.file("keystore/signing.properties")
            if (signingFile.exists()) {
                val props = signingFile.readLines()
                    .filter { it.contains('=') && !it.trim().startsWith("#") }
                    .associate {
                        val i = it.indexOf('=')
                        it.substring(0, i).trim() to it.substring(i + 1).trim()
                    }
                storeFile = rootProject.file(props["storeFile"] ?: "keystore/gclean.jks")
                storePassword = props["storePassword"]
                keyAlias = props["keyAlias"]
                keyPassword = props["keyPassword"]
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            // 资源瘦身：去掉未被引用的资源（含上游 UI 基座遗留的 40+ 语言死字符串）
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signingConfigs.getByName("release").storeFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            // 与 上游 原版一致：Material3 Expressive 组件需要实验 API
            freeCompilerArgs.addAll(
                "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
                "-opt-in=androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
            )
        }
    }

    sourceSets {
        getByName("main") {
            java.srcDirs("src/main/kotlin", "src/main/java")
        }
    }

    packaging {
        resources {
            excludes += setOf("META-INF/LICENSE*", "META-INF/*.version", "kotlin/**")
        }
    }
}

dependencies {
    compileOnly(files("libs/libxposed-api-100.aar"))
    compileOnly("androidx.recyclerview:recyclerview:1.3.2")

    implementation("io.github.libxposed:service:101.0.0")

    // —— 以下与 UI 基座 的依赖栈对齐（版本取其 libs.versions.toml）——
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    // 原版 上游 锁定的 material3（BOM 管的稳定版缺 ListItemShapes/Expressive API）
    implementation("androidx.compose.material3:material3:1.5.0-alpha28")
    implementation("androidx.compose.material:material-icons-core")
    implementation(files("libs/material-icons-custom.jar"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.navigationevent:navigationevent-compose:1.1.2")
    implementation("androidx.webkit:webkit:1.17.0")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("androidx.exifinterface:exifinterface:1.3.6")

    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-icons-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-nav-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:0.9.4")

    implementation("com.materialkolor:material-kolor:5.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("dev.rikka.rikkax.parcelablelist:parcelablelist:2.0.1")
    implementation("com.github.topjohnwu.libsu:core:6.0.0")
    implementation("com.github.topjohnwu.libsu:service:6.0.0")
    implementation("com.github.topjohnwu.libsu:io:6.0.0")
    implementation("com.google.accompanist:accompanist-drawablepainter:0.37.3")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.brotli:dec:0.1.2")
}
