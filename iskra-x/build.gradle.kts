plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val sharedResourcesDirectory = layout.buildDirectory.dir("generated/sharedResources")

android {
    namespace = "wtf.iskra.x"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "wtf.iskra.x"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = "0.1.0"
        ndk.abiFilters += "arm64-v8a"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes { debug { applicationIdSuffix = ".dev" } }
    androidResources.localeFilters += listOf("en", "ru", "de", "es", "fr", "ja", "b+zh+Hans")
    buildFeatures.compose = true
    packaging.jniLibs.useLegacyPackaging = false
    lint.error += listOf("MissingTranslation", "MissingQuantity", "ExtraTranslation", "HardcodedText")

    val fixtureDirectory = providers.gradleProperty("iskraXTestAssets")
    if (fixtureDirectory.isPresent) sourceSets.named("androidTest") { assets.directories.add(file(fixtureDirectory.get()).absolutePath) }
    sourceSets.named("main") { res.directories.add(sharedResourcesDirectory.get().asFile.absolutePath) }
}

// Оформление и правила защиты общие. Копируем только выбранные ресурсы.
val sharedResources = tasks.register<Sync>("copyStandaloneResources") {
    from(rootProject.file("app/src/main/res")) {
        include(
            "xml/backup_rules.xml", "xml/data_extraction_rules.xml", "xml/locales_config.xml",
            "mipmap-anydpi/ic_launcher.xml", "drawable/ic_launcher_foreground.xml",
            "drawable/ic_launcher_monochrome.xml", "values/ic_launcher_colors.xml", "values/themes.xml",
        )
    }
    into(sharedResourcesDirectory)
}
tasks.named("preBuild") { dependsOn(sharedResources) }

kotlin { jvmToolchain(21) }

dependencies {
    implementation(project(":design"))
    implementation(project(":iskra-x-core"))
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    constraints {
        implementation("androidx.lifecycle:lifecycle-viewmodel-savedstate:${libs.versions.lifecycle.get()}")
    }
}
