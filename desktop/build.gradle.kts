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

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:5.1.0")
    implementation("org.conscrypt:conscrypt-openjdk-uber:2.9.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:5.1.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}

compose.desktop {
    application {
        mainClass = "com.local.protonawg.desktop.MainKt"
        nativeDistributions {
            packageName = "WPToolkit"
            packageVersion = providers.environmentVariable("DESKTOP_PACKAGE_VERSION").orElse("2.0.0").get()
            modules("java.desktop", "java.net.http", "java.naming", "java.logging", "jdk.crypto.ec", "jdk.unsupported")
            windows {
                iconFile.set(project.file("src/main/resources/icon.ico"))
            }
        }
    }
}

val nativeDll = layout.buildDirectory.file("native/warp_dpi_windows.dll")
val ciadpiExe = layout.buildDirectory.file("ciadpi/ciadpi.exe")
val ciadpiDll = layout.buildDirectory.file("ciadpi/ciadpi.dll")
val ciadpiLicense = layout.buildDirectory.file("ciadpi/LICENSE")
tasks.withType<Test>().configureEach {
    systemProperty("warp.dpi.library", nativeDll.get().asFile.absolutePath)
    systemProperty("warp.ciadpi.executable", ciadpiExe.get().asFile.absolutePath)
    systemProperty("warp.ciadpi.library", ciadpiDll.get().asFile.absolutePath)
}

// Package the application image, not an installer. The bundled runtime travels with the EXE.
tasks.register<Zip>("portableZip") {
    dependsOn("createDistributable")
    val image = layout.buildDirectory.dir("compose/binaries/main/app/WPToolkit")
    from(image) { into("WPToolkit") }
    from(nativeDll) { into("WPToolkit/app") }
    from(ciadpiExe) { into("WPToolkit/app") }
    from(ciadpiDll) { into("WPToolkit/app") }
    from(ciadpiLicense) { into("WPToolkit/app"); rename { "ciadpi-LICENSE.txt" } }
    destinationDirectory.set(layout.buildDirectory.dir("portable"))
    archiveFileName.set("WPToolkit-${providers.environmentVariable("DESKTOP_VERSION").orElse("2.0.0").get()}-windows-x64.zip")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    doFirst {
        require(ciadpiDll.get().asFile.isFile) { "Experimental original ciadpi DLL missing" }
        require(ciadpiExe.get().asFile.isFile && ciadpiLicense.get().asFile.isFile) { "Original ciadpi executable or license missing" }
        require(nativeDll.get().asFile.isFile) { "Native ByeDPI DLL missing; build the native target first" }
        require(image.get().file("WPToolkit.exe").asFile.isFile) { "Windows launcher missing" }
        require(image.get().file("runtime/bin/java.dll").asFile.isFile) { "Bundled Java runtime missing" }
    }
}
