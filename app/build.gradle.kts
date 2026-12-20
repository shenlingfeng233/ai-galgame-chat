plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val generatedModelAssets = layout.buildDirectory.dir("generated/modelMetadataAssets")

// Model catalog lives inside the project; fall back to the workspace root layout during local development.
val modelMetadataFile = listOf(
    rootProject.projectDir.resolve("reasoning_effort_models.json"),
    rootProject.projectDir.parentFile.resolve("reasoning_effort_models.json"),
).firstOrNull { it.exists() } ?: rootProject.projectDir.resolve("reasoning_effort_models.json")
val copyModelMetadata = tasks.register<Copy>("copyModelMetadata") {
    from(modelMetadataFile)
    into(generatedModelAssets)
}

// The signing keystore is never committed. Provide it via -PzakoKeystore=<path>,
// place zako.keystore next to the project, or leave it absent to get an unsigned release APK.
val keystoreFile = listOfNotNull(
    providers.gradleProperty("zakoKeystore").orNull?.let { file(it) },
    rootProject.projectDir.resolve("zako.keystore"),
    rootProject.projectDir.parentFile.resolve("zako.keystore"),
).firstOrNull { it.exists() }
val zakoStorePassword = providers.gradleProperty("zakoStorePassword").orElse("zako123456")
val zakoKeyPassword = providers.gradleProperty("zakoKeyPassword").orElse("zako123456")

android {
    namespace = "com.ai.galgame.chat"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.ai.galgame.chat"
        minSdk = 27
        targetSdk = 36
        versionCode = 10
        versionName = "1.9"
    }

    signingConfigs {
        if (keystoreFile != null) {
            create("release") {
                storeFile = keystoreFile
                storePassword = zakoStorePassword.get()
                keyAlias = "zako"
                keyPassword = zakoKeyPassword.get()
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    buildFeatures { compose = true }
    sourceSets.getByName("main").assets.srcDir(generatedModelAssets)
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.named("preBuild").configure { dependsOn(copyModelMetadata) }

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.13.2")
}
