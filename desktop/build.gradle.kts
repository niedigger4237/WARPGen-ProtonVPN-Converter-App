import java.nio.file.Files
import java.util.zip.ZipFile
import org.gradle.api.artifacts.component.ModuleComponentIdentifier

plugins {
    kotlin("jvm") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
    id("org.jetbrains.compose") version "1.9.3"
}
kotlin {
    jvmToolchain(17)
    sourceSets.main { kotlin.srcDirs("../shared/core/src/main/kotlin", "../shared/ui/src/main/kotlin") }
    sourceSets.test { kotlin.srcDir("../shared/core/src/test/kotlin") }
}
sourceSets.main { resources.srcDir("../shared/core/src/main/resources") }

// Same build version used for the portable artifact, not a hard-coded About label.
val displayVersion = providers.environmentVariable("DESKTOP_VERSION")
    .orElse(providers.environmentVariable("DESKTOP_PACKAGE_VERSION")).orElse("1.2.0")
val versionResource = layout.buildDirectory.file("generated/toolkit-version/wptoolkit-version.txt")
val gitResource = layout.buildDirectory.file("generated/toolkit-version/wptoolkit-git.txt")
val gitRevision = providers.environmentVariable("GITHUB_SHA").orElse(providers.exec {
    workingDir(rootProject.projectDir.parentFile)
    commandLine("git", "rev-parse", "HEAD")
    isIgnoreExitValue = true
}.standardOutput.asText.map { it.trim() })
val generateVersionResource = tasks.register("generateVersionResource") {
    inputs.property("displayVersion", displayVersion)
    inputs.property("gitRevision", gitRevision)
    outputs.file(gitResource)
    outputs.file(versionResource)
    doLast {
        val file = versionResource.get().asFile
        file.parentFile.mkdirs()
        file.writeText(displayVersion.get())
        gitResource.get().asFile.writeText(gitRevision.get().takeIf { it.matches(Regex("[0-9a-f]{40}")) } ?: "unknown")
    }
}
tasks.named<org.gradle.language.jvm.tasks.ProcessResources>("processResources") {
    dependsOn(generateVersionResource)
    from(versionResource, gitResource)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("net.java.dev.jna:jna-platform:5.17.0")
    implementation(compose.material3)
    implementation(compose.animation)
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:5.1.0")
    implementation("org.conscrypt:conscrypt-openjdk-uber:2.9.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:5.1.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("org.json:json:20260814")
    testImplementation("junit:junit:4.13.2")
}

compose.desktop {
    application {
        mainClass = "com.niefigger.wptoolkit.desktop.MainKt"
        buildTypes.release.proguard {
            // First shrink unused code only. Keep bytecode transformations and
            // renaming out of the initial rollout for native/reflection safety.
            obfuscate.set(false)
            optimize.set(false)
            joinOutputJars.set(false)
            configurationFiles.from(project.file("compose-desktop.pro"))
        }
        nativeDistributions {
            packageName = "WPToolkit"
            packageVersion = providers.environmentVariable("DESKTOP_PACKAGE_VERSION").orElse("1.2.0").get()
            modules("java.desktop", "java.net.http", "java.naming", "java.logging", "jdk.crypto.ec", "jdk.unsupported")
            windows {
                iconFile.set(project.file("src/main/resources/icon.ico"))
            }
        }
    }
}

val ciadpiDll = layout.buildDirectory.file("ciadpi/ciadpi.dll")
val ciadpiLicense = layout.buildDirectory.file("ciadpi/LICENSE")
val nfProbe = providers.environmentVariable("WPTOOLKIT_NF_PROBE")
val nfProbeLicense = providers.environmentVariable("WPTOOLKIT_NF_PROBE_LICENSE")
tasks.withType<Test>().configureEach {
    inputs.file(ciadpiDll).withPathSensitivity(PathSensitivity.NONE)
    systemProperty("warp.ciadpi.library", ciadpiDll.get().asFile.absolutePath)
}

// Package the application image, not an installer. The bundled runtime travels with the EXE.
val shrinkPortable = providers.gradleProperty("wptoolkit.shrinkPortable")
    .map { it.toBooleanStrict() }.orElse(true)
val shrink = shrinkPortable.get()
val image = layout.buildDirectory.dir(
    if (shrink) "compose/binaries/main-release/app/WPToolkit" else "compose/binaries/main/app/WPToolkit"
)

// ProGuard rewrites signed JAR entries, invalidating their signature digests.
// Restore the exact resolved BC artifact under its existing classpath filename.
// Use a separate staging image so Compose's own outputs remain untouched.
val originalBc = configurations.named("runtimeClasspath").map { configuration ->
    configuration.incoming.artifactView {
        componentFilter { component ->
            component is ModuleComponentIdentifier &&
                component.group == "org.bouncycastle" && component.module == "bcprov-jdk18on"
        }
    }.files
}
val portableImage = layout.buildDirectory.dir("portable-image")
val preparePortableImage = tasks.register<Sync>("preparePortableImage") {
    dependsOn(if (shrink) "createReleaseDistributable" else "createDistributable")
    from(image)
    into(portableImage)
    inputs.files(originalBc).withPathSensitivity(PathSensitivity.NAME_ONLY)
    inputs.property("shrinkPortable", shrink)
    // Sync must restore the original signed artifact on each execution;
    // its source image contains the transformed version.
    doLast {
        val original = originalBc.get().singleFile
        val app = portableImage.get().dir("app").asFile
        val candidates = app.listFiles().orEmpty().filter { jar ->
            jar.isFile && jar.extension.equals("jar", ignoreCase = true) &&
                ZipFile(jar).use {
                    it.getEntry("org/bouncycastle/util/encoders/Base64.class") != null
                }
        }
        require(candidates.size == 1) { "Expected exactly one packaged BouncyCastle JAR; found ${candidates.map { it.name }}" }
        val target = candidates.single()
        original.copyTo(target, overwrite = true)
        require(Files.mismatch(original.toPath(), target.toPath()) == -1L) {
            "Packaged BouncyCastle JAR differs from the signed original"
        }
        logger.lifecycle("Preserved original signed BouncyCastle JAR: ${target.name} (${target.length()} bytes)")
    }
}
tasks.register<Zip>("portableZip") {
    dependsOn(preparePortableImage)
    duplicatesStrategy = DuplicatesStrategy.FAIL
    from(portableImage)
    exclude("**/warp_dpi_windows.dll", "**/ciadpi.exe")
    from(ciadpiDll) { into("app") }
    from(ciadpiLicense) { into("app"); rename { "ciadpi-LICENSE.txt" } }
    if (nfProbe.isPresent) {
        from(nfProbe.get()) { into("app"); rename { "nf-probe.exe" } }
        from(nfProbeLicense.get()) { into("licenses/NFCore"); rename { "LICENSE" } }
        from("../tools/nf-probe/README.md") { into("licenses/NFCore") }
    }
    from("../shared/core/src/main/resources/generator/byedpi-manager") {
        include("LICENSE", "NOTICE.txt")
        into("licenses/ByeDPIManager")
    }
    destinationDirectory.set(layout.buildDirectory.dir("portable"))
    archiveFileName.set("WPToolkit-${providers.environmentVariable("DESKTOP_VERSION").orElse("1.2.0").get()}-windows-x64.zip")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    doFirst {
        if (nfProbe.isPresent) {
            require(file(nfProbe.get()).isFile && file(nfProbeLicense.get()).isFile) { "NF Core probe or license missing" }
        }
        require(ciadpiDll.get().asFile.isFile) { "Original ciadpi DLL missing" }
        require(ciadpiLicense.get().asFile.isFile) { "Original ciadpi license missing" }
        require(portableImage.get().file("WPToolkit.exe").asFile.isFile) { "Windows launcher missing" }
        require(portableImage.get().file("runtime/bin/java.dll").asFile.isFile) { "Bundled Java runtime missing" }
    }
}
