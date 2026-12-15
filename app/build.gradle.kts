plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/** The asset name the app opens the dictionary by. */
val DICTIONARY_ASSET = "dictionary.bin"

// The dictionary file that :dictionary compiles from Open English WordNet.
val dictionary = configurations.dependencyScope("dictionary")
val dictionaryFile = configurations.resolvable("dictionaryFile") {
    extendsFrom(dictionary.get())
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, "quokka-dictionary"))
}
// And the license files of the release it is compiled from.
val dictionaryLicenseFiles = configurations.resolvable("dictionaryLicenseFiles") {
    extendsFrom(dictionary.get())
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, "quokka-dictionary-licenses"))
}

android {
    namespace = "app.quokka"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.quokka.reader"
        minSdk = 33
        targetSdk = 36
        versionCode = 22
        versionName = "0.1.21"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signed with the debug key so the release build installs on the emulator for checks.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }

    androidResources {
        // The app memory-maps the dictionary, which only works on an uncompressed asset.
        noCompress += DICTIONARY_ASSET
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        // The app deliberately targets API 36 while compiling against API 37.2.
        disable += "OldTargetApi"
        // Android draws the splash icon at its specified 288 dp vector size.
        disable += "VectorRaster"
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions { allWarningsAsErrors.set(true) }
}

dependencies {
    implementation(project(":engine"))
    implementation(project(":dictionary"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.splashscreen)
    implementation(libs.customview)
    implementation(libs.androidsvg)
    implementation(libs.coroutines.android)
    testImplementation(kotlin("test-junit5"))
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.core)
    androidTestImplementation(libs.test.ext.junit)
    androidTestImplementation(libs.uiautomator)
    "dictionary"(project(":dictionary"))
}

tasks.withType<Test> {
    // The source rules read these trees directly, including instrumentation tests.
    inputs.files(fileTree("src/main/kotlin"), fileTree("src/androidTest/kotlin"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
    maxHeapSize = "1g"
    useJUnitPlatform()
}

/** Copies the compiled dictionary, and its release's licenses under licenses/open_english_wordnet/, into a generated assets directory. */
@CacheableTask
abstract class DictionaryAsset : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val dictionary: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val licenses: ConfigurableFileCollection

    @get:Input
    abstract val assetName: Property<String>

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun copy() {
        val directory = assets.get().asFile
        directory.deleteRecursively()
        dictionary.singleFile.copyTo(File(directory, assetName.get()))
        for (license in licenses) license.copyTo(File(directory, "licenses/open_english_wordnet/${license.name}"))
    }
}

androidComponents {
    onVariants { variant ->
        val asset = tasks.register<DictionaryAsset>("${variant.name}DictionaryAsset") {
            dictionary.from(dictionaryFile)
            licenses.from(dictionaryLicenseFiles)
            assetName.set(DICTIONARY_ASSET)
        }
        variant.sources.assets?.addGeneratedSourceDirectory(asset, DictionaryAsset::assets)
    }
}
