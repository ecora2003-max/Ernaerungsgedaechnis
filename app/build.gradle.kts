plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
val pixelNanoRecipeUi = providers.gradleProperty("egPixelNanoRecipeUi").orNull == "true"
val pixelNanoProbe = providers.gradleProperty("egPixelNanoProbe").orNull == "true"
val pixelUiSmoke = providers.gradleProperty("egPixelUiSmoke").orNull == "true"

check(listOf(pixelNanoRecipeUi, pixelNanoProbe, pixelUiSmoke, providers.gradleProperty("egWatchSpike").orNull == "true").count { it } <= 1) {
    "Select one isolated hardware profile"
}

android {
    namespace="de.ernaehrung.demo"
    compileSdk=36
    defaultConfig {
        applicationId="de.ernaehrung.demo"
        minSdk=26
        targetSdk=35
        versionCode=14
        versionName="0.14.0"
        manifestPlaceholders["appLabel"] = "Ernährung · Demo"
        testInstrumentationRunner = if (pixelUiSmoke || pixelNanoProbe || pixelNanoRecipeUi) "androidx.test.runner.AndroidJUnitRunner"
            else "de.ernaehrung.demo.SyntheticPersistenceInstrumentation"
    }
    compileOptions { sourceCompatibility=JavaVersion.VERSION_17;targetCompatibility=JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget="17" }
    buildFeatures { compose=true }
    buildTypes {
        getByName("debug") {
            // Explicit isolated hardware-test build; never replaces the user's
            // installed sandbox or its signing identity/data. Default unchanged.
            if (pixelNanoRecipeUi) {
                applicationIdSuffix = ".localrunner.nanorecipeui"
                manifestPlaceholders["appLabel"] = "EG · Pixel Rezept-KI-Test"
            } else if (pixelNanoProbe) {
                applicationIdSuffix = ".localrunner.nano"
                manifestPlaceholders["appLabel"] = "EG · Pixel Nano-Test"
            } else if (pixelUiSmoke) {
                check(providers.gradleProperty("egWatchSpike").orNull != "true") { "Select one isolated test package" }
                applicationIdSuffix = ".localrunner.ui"
                manifestPlaceholders["appLabel"] = "EG · Pixel UI-Test"
            } else if (providers.gradleProperty("egWatchSpike").orNull == "true") {
                applicationIdSuffix = ".watchspike"
                manifestPlaceholders["appLabel"] = "EG · Watch-Test"
            }
        }
    }
    testOptions { unitTests.isIncludeAndroidResources=true }
    packaging { resources.excludes+="/META-INF/{AL2.0,LGPL2.1}" }
    sourceSets["test"].resources.srcDir("schemas")
    sourceSets["test"].resources.srcDir("src/sharedTest/assets")
    sourceSets["androidTest"].assets.srcDir("src/sharedTest/assets")
    // One synthetic migration fixture runs against both host and platform SQLite.
    // Published schema assets are packaged only in the instrumentation APK.
    sourceSets["test"].java.srcDir("src/sharedTest/java")
    sourceSets["androidTest"].java.srcDir("src/sharedTest/java")
    sourceSets["androidTest"].assets.srcDir("schemas")
    if (pixelUiSmoke || pixelNanoProbe || pixelNanoRecipeUi) {
        val profile = when {
            pixelNanoRecipeUi -> "pixelNanoRecipeUiTest"
            pixelNanoProbe -> "pixelNanoTest"
            else -> "pixelUiTest"
        }
        if (pixelNanoRecipeUi) {
            sourceSets["test"].java.srcDirs("src/$profile/shared", "src/$profile/unit")
        }
        sourceSets["debug"].manifest.srcFile("src/$profile/subject/AndroidManifest.xml")
        sourceSets["androidTest"].apply {
            java.setSrcDirs(listOf("src/$profile/java"))
            if (pixelNanoRecipeUi) java.srcDir("src/$profile/shared")
            assets.setSrcDirs(emptyList<String>())
            manifest.srcFile("src/pixelUiTest/AndroidManifest.xml")
        }
    }
}
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
dependencies {
    implementation(project(":nano-runtime"))
    // Bounded, local-only parsing of published Netto branch-offer HTML. The
    // parser never fetches a resource or follows the mutating wishlist link.
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    val bom=platform("androidx.compose:compose-bom:2024.12.01")
    implementation(bom)
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("com.google.zxing:core:3.5.3")
    // Bundled Latin OCR model: photo processing works offline; no cloud OCR/API key.
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation(bom)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("androidx.room:room-testing:2.7.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    androidTestImplementation(bom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    if (pixelNanoRecipeUi) {
        androidTestImplementation("androidx.test.ext:junit:1.3.0")
        androidTestImplementation("androidx.test:runner:1.7.0")
        androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    } else {
        androidTestImplementation("androidx.test.ext:junit:1.2.1")
        androidTestImplementation("androidx.test:runner:1.6.2")
    }
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
// ML Kit beta4 needs the newer stdlib at RUNTIME. The SDK lives behind the
// Java-only nano-runtime API so the existing Kotlin/Compose/KSP 2.0 compiler
// retains its matching compile ABI, without skipping metadata checks or
// downgrading the SDK runtime. Verified in an isolated compile/package probe;
// the complete application regression must also pass with the new runtime.
configurations.matching { it.name.endsWith("CompileClasspath") }.configureEach {
    resolutionStrategy.force("org.jetbrains.kotlin:kotlin-stdlib:2.0.21",
        "org.jetbrains.kotlin:kotlin-stdlib-common:2.0.21",
        "org.jetbrains.kotlin:kotlin-stdlib-jdk7:2.0.21", "org.jetbrains.kotlin:kotlin-stdlib-jdk8:2.0.21")
}
tasks.withType<Test>().configureEach {
    maxHeapSize="2g"
    // Optional writable JVM home for sandboxed build hosts; normal Android Studio/CI is unchanged.
    providers.gradleProperty("testHome").orNull?.let { path ->
        val directory = file(path)
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create testHome: $directory" }
        systemProperty("user.home", directory.absolutePath)
    }
    providers.gradleProperty("robolectricSdkDir").orNull?.let { path ->
        val directory = file(path)
        check(directory.isDirectory) { "Robolectric SDK directory is missing: $directory" }
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", directory.absolutePath)
    }
    // Optional build-host proxy, never embedded into the application.
    listOf("https.proxyHost","https.proxyPort","http.proxyHost","http.proxyPort","javax.net.ssl.trustStore").forEach { key->
        System.getProperty(key)?.let {systemProperty(key,it)}
    }
    systemProperty("robolectric.dependency.repo.url","https://repo.maven.apache.org/maven2")
}
