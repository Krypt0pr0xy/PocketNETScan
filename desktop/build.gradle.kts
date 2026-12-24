plugins {
    id("org.jetbrains.kotlin.jvm") version "2.3.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21"
    id("org.jetbrains.compose") version "1.10.3"
}

/**
 * PocketNETScan für Linux (Debian/Ubuntu, Arch): eigene Oberfläche mit Compose Desktop, die
 * Netzwerk-Logik (Scanner, Werkzeuge, Sicherheit, Speedtest …) ist dieselbe wie in der Android-App
 * (Quelltext aus ../app). Version = versionName der Android-App.
 */
val appVersion = Regex("versionName = \"([^\"]+)\"").find(file("../app/build.gradle.kts").readText())!!.groupValues[1]
version = appVersion
val buildId = providers.gradleProperty("buildId").getOrElse("0")

kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

/** Pure-Kotlin files of the Android app that the desktop version uses unchanged. */
val shared = listOf(
    "net/Calc.kt", "net/DeviceType.kt", "net/Discovery.kt", "net/DnsSd.kt", "net/HostScanner.kt", "net/HttpCheck.kt",
    "net/Icmp.kt", "net/InternetCheck.kt", "net/Iperf.kt", "net/Ipv4.kt", "net/Mac.kt", "net/NetMap.kt", "net/NetSecurity.kt",
    "net/PortScanner.kt", "net/Ports.kt", "net/Snmp.kt", "net/SpeedTest.kt", "net/Transport.kt", "net/Udp.kt", "net/WifiInfo.kt",
    "ui/NetMapView.kt",
)
sourceSets {
    main {
        kotlin.srcDir("../app/src/main/java")
        kotlin.include("app/pocketnetscan/desktop/**", "app/pocketnetscan/dtr/**", *shared.map { "app/pocketnetscan/$it" }.toTypedArray())
        resources.srcDir("../app/src/main/assets")
        resources.include("i18n_en.txt", "oui.txt.gz", "icon.png")
    }
}

val linuxRt by configurations.creating
dependencies {
    implementation(compose.desktop.common)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.apache.pdfbox:pdfbox:3.0.5")
    runtimeOnly(compose.desktop.currentOs)
    linuxRt(compose.desktop.linux_x64)
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}

compose.desktop {
    application {
        mainClass = "app.pocketnetscan.desktop.MainKt"
        jvmArgs += listOf("-Djava.library.path=${layout.buildDirectory.get().asFile}/native")
    }
}

/** libpnsnative.so for the PC: the same ICMP code as on Android (ping sockets, no root). */
val nativeLib by tasks.registering(Exec::class) {
    val out = layout.buildDirectory.file("native/libpnsnative.so").get().asFile
    val src = file("../app/src/main/cpp")
    inputs.dir(src); outputs.file(out)
    doFirst { out.parentFile.mkdirs() }
    val jh = System.getProperty("java.home")
    commandLine("gcc", "-O2", "-shared", "-fPIC", "-I$jh/include", "-I$jh/include/linux", "-I${src}",
        "$src/icmp.c", "$src/icmp6.c", "$src/jni.c", "-o", out.absolutePath)
}

/** One runnable JAR with everything for Linux x64. */
val jarLinux by tasks.registering(Jar::class) {
    group = "distribution"
    archiveFileName.set("PocketNETScan.jar")
    destinationDirectory.set(layout.buildDirectory.dir("dist"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    isZip64 = true
    manifest { attributes("Main-Class" to "app.pocketnetscan.desktop.MainKt", "PNS-Version" to appVersion, "PNS-Build" to buildId) }
    from(sourceSets.main.get().output)
    val cp = configurations.runtimeClasspath.get().filter { !it.name.contains("skiko-awt-runtime") } + linuxRt
    dependsOn(configurations.runtimeClasspath, linuxRt)
    // of the ~10 000 icons only the imported ones (the JAR was 80 MB with all of them)
    val icons = Regex("import androidx\\.compose\\.material\\.icons\\.((?:automirrored\\.)?filled)\\.(\\w+)").let { r ->
        (fileTree("src/main/kotlin") + files("../app/src/main/java/app/pocketnetscan/ui/NetMapView.kt")).files
            .flatMap { f -> r.findAll(f.readText()).map { it.groupValues[1].replace('.', '/') + "/" + it.groupValues[2] + "Kt.class" } }.toSet()
    }
    val iconDir = Regex("androidx/compose/material/icons/((?:automirrored/)?(?:filled|outlined|rounded|sharp|twotone)/.+)")
    exclude { e -> !e.isDirectory && iconDir.matchEntire(e.path)?.let { it.groupValues[1] !in icons } == true }
    entryCompression = ZipEntryCompression.STORED   // the packages compress better than the JAR
    from({ cp.map { if (it.isDirectory) it else zipTree(it) } }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/*.EC", "META-INF/versions/9/module-info.class", "module-info.class")
    }
}
tasks.withType<Test>().configureEach { systemProperty("java.awt.headless", "true"); systemProperty("java.library.path", "${layout.buildDirectory.get().asFile}/native"); dependsOn(nativeLib) }
afterEvaluate { tasks.findByName("run")?.dependsOn(nativeLib) }
