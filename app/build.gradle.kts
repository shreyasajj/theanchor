import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    jacoco
}

/**
 * The release key. Android installs an update only when it carries the same
 * signature as the installed app, so every build must use one fixed key. CI
 * passes it in through ANCHOR_* environment variables (from repository
 * secrets); on a developer machine it is read from
 * ~/.android/anchor-release.properties. With neither, release falls back to
 * the debug key, which is created per machine: such a build installs only
 * fresh, never over an existing one.
 */
val releaseKey: Map<String, String>? =
    System.getenv("ANCHOR_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }?.let { file ->
        mapOf(
            "storeFile" to file,
            "storePassword" to System.getenv("ANCHOR_KEYSTORE_PASSWORD").orEmpty(),
            "keyAlias" to System.getenv("ANCHOR_KEY_ALIAS").orEmpty(),
            "keyPassword" to System.getenv("ANCHOR_KEY_PASSWORD").orEmpty(),
        )
    } ?: File(System.getProperty("user.home"), ".android/anchor-release.properties")
        .takeIf { it.isFile }
        ?.let { file ->
            val props = Properties().apply { file.inputStream().use { load(it) } }
            props.stringPropertyNames().associateWith { props.getProperty(it) }
        }

android {
    namespace = "com.anchor"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.anchor"
        minSdk = 33
        targetSdk = 35
        // A release build gets its version from CI (the vX.Y.Z tag it is released as):
        // VERSION_NAME is X.Y.Z and VERSION_CODE is X * 1000000 + Y * 1000 + Z, so every
        // update is a step up. Other builds stay at 0.0.0-dev and 1.
        versionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = System.getenv("VERSION_NAME")?.takeIf { it.isNotBlank() } ?: "0.0.0-dev"
    }

    signingConfigs {
        if (releaseKey != null) {
            create("release") {
                storeFile = file(releaseKey.getValue("storeFile"))
                storePassword = releaseKey.getValue("storePassword")
                keyAlias = releaseKey.getValue("keyAlias")
                keyPassword = releaseKey.getValue("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Personal sideload: keep stack traces readable, but ship a real
            // release build. Debug Compose is markedly slower to scroll.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }
}

// Unit-test coverage comes from the JaCoCo agent, not AGP's
// enableUnitTestCoverage: AGP instruments the classes ahead of time, and the
// coverage of every test run under Robolectric's sandbox class loader was
// lost. The agent sees those classes, given includeNoLocationClasses, since
// the sandbox loads them without a code source.
jacoco { toolVersion = libs.versions.jacoco.get() }

/**
 * The three test levels CI reports apart, chosen with -PtestLevel. Tests are
 * marked with a JUnit category and stay beside the code they test:
 *  - unit (no category): one class, its collaborators faked;
 *  - component (ComponentTest): one screen, activity, service or receiver,
 *    run under Robolectric with its collaborators faked;
 *  - integration (IntegrationTest): real pieces together, through the Hilt
 *    graph, Room, DataStore and HTTP against a local server.
 * Without the property every level runs, as a developer usually wants.
 */
val testLevel: String? = providers.gradleProperty("testLevel").orNull
val componentCategory = "com.anchor.testing.ComponentTest"
val integrationCategory = "com.anchor.testing.IntegrationTest"

tasks.withType<Test>().configureEach {
    // Robolectric with Compose and the Hilt graph needs more than the default heap.
    maxHeapSize = "3g"
    extensions.configure(JacocoTaskExtension::class.java) {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
    useJUnit {
        when (testLevel) {
            null, "all" -> Unit
            "unit" -> excludeCategories(componentCategory, integrationCategory)
            "component" -> includeCategories(componentCategory)
            "integration" -> includeCategories(integrationCategory)
            else -> throw GradleException("testLevel must be unit, component or integration, not '$testLevel'")
        }
    }
}

/**
 * The unit-test coverage report CI gates on, at
 * build/reports/jacoco/jacocoDebugUnitTestReport/jacocoDebugUnitTestReport.xml.
 * AGP's own report cannot leave anything out; this one drops the code that
 * Hilt, Dagger, Room and the Compose compiler write for us, which no test of
 * ours could or should cover.
 */
val coverageExclusions = listOf(
    "**/R.class", "**/R$*.class", "**/BuildConfig.*", "**/Manifest*.*",
    "**/Hilt_*.*", "**/*_HiltModules*.*", "**/*_HiltComponents*.*", "**/Dagger*.*",
    "**/*_Factory*.*", "**/*_MembersInjector.*", "**/*_GeneratedInjector.*",
    "**/*_Provide*Factory*.*", "**/*_ComponentTreeDeps*.*",
    "hilt_aggregated_deps/**", "dagger/**",
    "**/*_Impl*.*", "**/*Dao_Impl*.*",
    "**/ComposableSingletons$*.*",
)

tasks.register<JacocoReport>("jacocoDebugUnitTestReport") {
    group = "verification"
    description = "Unit-test coverage of the debug build, without generated code."
    dependsOn("testDebugUnitTest")
    val build = layout.buildDirectory
    executionData.setFrom(
        build.file("jacoco/testDebugUnitTest.exec")
    )
    // The classes as the tests ran them: after Hilt's bytecode transform,
    // which rewrites every @AndroidEntryPoint class. Matched against the
    // compiler's own output instead, those classes' coverage would be lost.
    classDirectories.setFrom(
        files(build.dir("intermediates/classes/debug/transformDebugClassesWithAsm/dirs"))
            .asFileTree.matching { exclude(coverageExclusions) }
    )
    sourceDirectories.setFrom(files("src/main/java"))
    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(false)
    }
}

// AGP 9 compiles Kotlin itself, so the options live on the kotlin extension
// rather than in android { kotlinOptions }.
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
        )
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.navigation.compose)
    debugImplementation(libs.compose.ui.tooling)
    // Hosts createComposeRule's activity in Robolectric component tests.
    debugImplementation(libs.compose.ui.test.manifest)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.datastore.preferences)
    implementation(libs.documentfile)
    implementation(libs.work.runtime)

    implementation(libs.retrofit)
    implementation(libs.retrofit.serialization)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.turbine)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.room.testing)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.work.testing)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.hilt.testing)
    kspTest(libs.hilt.compiler)

    // AGP's lint tool (lint-gradle) resolves its own classpath, which the root
    // build.gradle.kts constraints don't reach, and it brings in versions with
    // published security advisories. It runs only on the build machine; raise
    // them here for the same reason as there.
    constraints {
        add("androidLintTool", libs.buildscript.bcprov)
        add("androidLintTool", libs.buildscript.bcpkix)
        add("androidLintTool", libs.buildscript.bcutil)
        add("androidLintTool", libs.buildscript.commons.lang3)
        add("androidLintTool", libs.buildscript.httpclient)
        add("androidLintTool", libs.buildscript.guava)

        // GHSA-xxph-c9ww-hj94: the Hilt and Room annotation processors bring in
        // a vulnerable guava too. The KSP and Hilt processor classpaths extend
        // these two. Remove once both ship 33.7.2 or later.
        add("ksp", libs.buildscript.guava)
        add("kspTest", libs.buildscript.guava)
    }
}
