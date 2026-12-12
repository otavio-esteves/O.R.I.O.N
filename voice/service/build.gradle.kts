import java.security.MessageDigest
import java.util.zip.ZipFile
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.library)
}

val neuralVoiceAar = providers.gradleProperty("orionNeuralVoiceAar").orNull?.let { rootProject.file(it) }
val phonemizerAar = providers.gradleProperty("orionNeuralVoicePhonemizerAar").orNull?.let { rootProject.file(it) }
val supertonicPreview = providers.gradleProperty("orionNeuralVoiceProfile").orNull == "supertonic-pt"
val previewBuildType = "s21CortexPreview"
val s21PreviewEnabled = providers.gradleProperty("orionS21CortexPreview").map(String::toBoolean).orElse(false)
val ambientQualification = providers.gradleProperty("orionAmbientQualification").map(String::toBoolean).orElse(false)
val ambientPreview = s21PreviewEnabled.get() && ambientQualification.get()
val ambientSpeakerAar = providers.gradleProperty("orionAmbientSpeakerAar").orNull?.let { rootProject.file(it) }
val ambientParakeetAar = providers.gradleProperty("orionAmbientParakeetAar").orNull?.let { rootProject.file(it) }
check(ambientParakeetAar == null || (ambientQualification.get() && ambientSpeakerAar == null && neuralVoiceAar == null))
check(phonemizerAar == null || (ambientPreview && ambientParakeetAar != null && neuralVoiceAar == null))
val sherpaHash = if (ambientParakeetAar != null) "7744a3a8f08f017d59c2d8ed8d9b700345561f5abe9f4e06dc6eaef3a0b977b4"
    else "e65fc8f60714f95649914bdab79d6c98a6bcd71c8417f12e17c44485fee3a610"
val neuralApiDir = layout.buildDirectory.dir("orionNeuralVoiceApi")
val neuralApi = (neuralVoiceAar ?: ambientSpeakerAar ?: ambientParakeetAar)?.let { input ->
    tasks.register<ExtractOrionVoiceApi>("extractOrionNeuralVoiceApi") {
        archive.set(input)
        expectedSha256.set(sherpaHash)
        destination.set(neuralApiDir)
    }
}

val phonemizerApi = phonemizerAar?.let { input ->
    tasks.register<ExtractOrionVoiceApi>("extractOrionPhonemizerApi") {
        archive.set(input)
        expectedSha256.set("e8cf1b31c85a199f3258144bc5c4c23b1ce942c3e5ed7fea7dd0d4227980e285")
        destination.set(layout.buildDirectory.dir("orionPhonemizerApi"))
    }
}

abstract class ExtractOrionVoiceApi : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val archive: RegularFileProperty
    @get:Input abstract val expectedSha256: Property<String>
    @get:OutputDirectory abstract val destination: DirectoryProperty

    @TaskAction fun extract() {
        val input = archive.get().asFile
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(input.readBytes()).joinToString("") { "%02x".format(it) }
        check(hash == expectedSha256.get()) { "Unexpected Android voice runtime SHA-256." }
        val output = destination.file("classes.jar").get().asFile
        output.parentFile.mkdirs()
        ZipFile(input).use { zip ->
            val classes = checkNotNull(zip.getEntry("classes.jar")) { "Missing voice runtime classes.jar." }
            zip.getInputStream(classes).use { stream ->
                output.outputStream().use { stream.copyTo(it) }
            }
        }
    }
}

android {
    namespace = "network.orion.voice.service"
    compileSdk = libs.versions.compile.sdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()
    defaultConfig {
        minSdk = libs.versions.min.sdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }
    buildTypes {
        debug { ndk { abiFilters += setOf("arm64-v8a", "x86_64") } }
        release { ndk { abiFilters += "arm64-v8a" } }
        if (neuralVoiceAar != null || ambientPreview) {
            create(previewBuildType) {
                initWith(getByName("release"))
                matchingFallbacks += "release"
            }
        }
    }
}

androidComponents.onVariants { variant ->
    val preview = variant.buildType == previewBuildType
    val ambient = ambientQualification.get() && (variant.buildType == "debug" || preview && ambientPreview)
    if (preview && (neuralVoiceAar != null || phonemizerAar != null || supertonicPreview)) {
        variant.sources.kotlin!!.addStaticSourceDirectory("src/neural/kotlin")
        val frontend = when {
            supertonicPreview -> "neuralSupertonic"
            phonemizerAar != null -> "neuralPhonemizer"
            else -> "neuralBuiltIn"
        }
        variant.sources.kotlin!!.addStaticSourceDirectory("src/$frontend/kotlin")
        if (phonemizerAar != null) variant.sources.assets!!.addStaticSourceDirectory("src/neuralPhonemizer/assets")
    } else variant.sources.kotlin!!.addStaticSourceDirectory("src/platform/kotlin")
    if (ambient) {
        variant.sources.manifests.addStaticManifestFile("src/ambientQualification/AndroidManifest.xml")
        variant.sources.kotlin!!.addStaticSourceDirectory("src/ambientQualification/kotlin")
        variant.sources.assets!!.addStaticSourceDirectory("src/ambientQualification/assets")
    } else variant.sources.kotlin!!.addStaticSourceDirectory("src/noAmbientQualification/kotlin")
    val speakerSources = if (ambient && ambientSpeakerAar != null) "src/ambientSpeaker/kotlin"
        else "src/noAmbientSpeaker/kotlin"
    variant.sources.kotlin!!.addStaticSourceDirectory(speakerSources)
    val parakeetSources = if (ambient && ambientParakeetAar != null) "src/ambientParakeet/kotlin"
        else "src/noAmbientParakeet/kotlin"
    variant.sources.kotlin!!.addStaticSourceDirectory(parakeetSources)
}

dependencies {
    phonemizerApi?.let { task ->
        add("${previewBuildType}CompileOnly", files(task.flatMap { it.destination.file("classes.jar") }))
    }
    if (neuralVoiceAar != null) {
        add("${previewBuildType}CompileOnly", files(neuralApiDir.map { it.file("classes.jar") }).builtBy(checkNotNull(neuralApi)))
    }
    if (ambientSpeakerAar != null) {
        check(ambientQualification.get() && neuralVoiceAar == null)
    }
    if (ambientSpeakerAar != null || ambientParakeetAar != null) {
        add("debugCompileOnly", files(neuralApiDir.map { it.file("classes.jar") }).builtBy(checkNotNull(neuralApi)))
        if (ambientPreview) {
            add("${previewBuildType}CompileOnly", files(neuralApiDir.map { it.file("classes.jar") }).builtBy(checkNotNull(neuralApi)))
        }
    }
    (ambientSpeakerAar ?: ambientParakeetAar)?.let { androidTestImplementation(files(it)) }
    api(project(":voice:ipc"))
    implementation(project(":core:time"))
    implementation(libs.androidx.core)
    implementation(libs.coroutines.android)
    testImplementation(libs.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
