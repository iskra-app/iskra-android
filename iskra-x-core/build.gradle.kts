import java.io.File
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties

plugins {
    alias(libs.plugins.android.library)
}

abstract class ImportFoundation : DefaultTask() {
    @get:InputDirectory abstract val artifact: DirectoryProperty
    @get:InputFile abstract val opensslPin: RegularFileProperty
    @get:OutputDirectory abstract val kotlinOutput: DirectoryProperty
    @get:OutputDirectory abstract val jniOutput: DirectoryProperty

    @TaskAction
    fun importFiles() {
        val directory = artifact.get()
        val sources = listOf("AccountSession.kt", "AndroidAccountStorage.kt")
        val library = "libiskra_x_sdk.so"
        val metadata = "build.properties"
        val files = sources + listOf(library, metadata)
        val checksum = Regex("([0-9a-f]{64})  ([a-zA-Z0-9_.]+)")
        val sums = directory.file("SHA256SUMS").asFile.readLines().map { line ->
            val (_, hash, filename) = checkNotNull(checksum.matchEntire(line)) { "Invalid Iskra X SDK checksum" }.groupValues
            filename to hash
        }
        check(sums.size == files.size && sums.map { it.first }.toSet() == files.toSet()) {
            "Incomplete Iskra X SDK checksum manifest"
        }
        sums.forEach { (filename, expected) ->
            val hash = MessageDigest.getInstance("SHA-256")
            DigestInputStream(directory.file(filename).asFile.inputStream(), hash).use { it.transferTo(OutputStream.nullOutputStream()) }
            check(HexFormat.of().formatHex(hash.digest()) == expected) { "Iskra X SDK checksum mismatch for $filename" }
        }
        val expected = Properties().apply { opensslPin.get().asFile.inputStream().use(::load) }
        val build = Properties().apply { directory.file(metadata).asFile.inputStream().use(::load) }
        expected.stringPropertyNames().forEach { key ->
            check(build.getProperty(key) == expected.getProperty(key)) { "Iskra X SDK does not match $key" }
        }
        check(build.getProperty("abi") == "arm64-v8a" && build.getProperty("api") == "29"
            && build.getProperty("elf.page.size") == "16384") { "Incompatible Iskra X SDK target" }

        sources.forEach { name ->
            directory.file(name).asFile.copyTo(kotlinOutput.get().file(name).asFile, overwrite = true)
        }
        directory.file(library).asFile.copyTo(jniOutput.get().file("arm64-v8a/$library").asFile, overwrite = true)
    }
}

android {
    namespace = "wtf.iskra.x.account"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig.minSdk = libs.versions.minSdk.get().toInt()
}

val foundation = tasks.register<ImportFoundation>("importFoundation") {
    artifact.set(layout.dir(providers.gradleProperty("iskraXNativeArtifact").map { File(it) }))
    opensslPin.set(rootProject.layout.projectDirectory.file("scripts/iskra-x-openssl.properties"))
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
