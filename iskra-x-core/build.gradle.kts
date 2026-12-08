import java.io.File

plugins {
    alias(libs.plugins.android.library)
}

abstract class ImportFoundation : DefaultTask() {
    @get:InputFile abstract val sessionSource: RegularFileProperty
    @get:InputFile abstract val storageSource: RegularFileProperty
    @get:InputFile abstract val rustLibrary: RegularFileProperty
    @get:OutputDirectory abstract val kotlinOutput: DirectoryProperty
    @get:OutputDirectory abstract val jniOutput: DirectoryProperty

    @TaskAction
    fun importFiles() {
        check(rustLibrary.get().asFile.name == "libiskra_x_sdk.so")
        sessionSource.get().asFile.copyTo(kotlinOutput.get().file("AccountSession.kt").asFile, overwrite = true)
        storageSource.get().asFile.copyTo(kotlinOutput.get().file("AndroidAccountStorage.kt").asFile, overwrite = true)
        rustLibrary.get().asFile.copyTo(jniOutput.get().file("arm64-v8a/libiskra_x_sdk.so").asFile, overwrite = true)
    }
}

android {
    namespace = "wtf.iskra.x.account"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig.minSdk = libs.versions.minSdk.get().toInt()
}

val bindingsRoot = providers.gradleProperty("iskraXBindings").map { File(it) }
val rustLibraryPath = providers.gradleProperty("iskraXNativeLibrary").map { File(it) }
val foundation = tasks.register<ImportFoundation>("importFoundation") {
    sessionSource.fileProvider(bindingsRoot.map { it.resolve("AccountSession.kt") })
    storageSource.fileProvider(bindingsRoot.map { it.resolve("android/AndroidAccountStorage.kt") })
    rustLibrary.fileProvider(rustLibraryPath)
    kotlinOutput.set(layout.buildDirectory.dir("generated/foundation/kotlin"))
    jniOutput.set(layout.buildDirectory.dir("generated/foundation/jniLibs"))
}
androidComponents {
    onVariants { variant ->
        variant.sources.kotlin?.addGeneratedSourceDirectory(foundation, ImportFoundation::kotlinOutput)
        variant.sources.jniLibs?.addGeneratedSourceDirectory(foundation, ImportFoundation::jniOutput)
    }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(variantOf(libs.jna) { artifactType("aar") })
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.zxing.core)
}
