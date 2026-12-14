plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

group = "com.hizeric"
version = "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

// Paper publishes no non-SNAPSHOT paper-api for the 1.21.11 line (maven-metadata.xml lists only
// 1.21.11-rc*/pre*/R0.1-SNAPSHOT), so the floor stays a SNAPSHOT; dependency locking pins the
// resolved graph in gradle.lockfile instead.
val paperFloorApi = "io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT"
val paper26Api = "io.papermc.paper:paper-api:26.3.build.273-stable"
val mockBukkitFloor = "org.mockbukkit.mockbukkit:mockbukkit-v1.21:4.116.3"
val mockBukkit26 = "org.mockbukkit.mockbukkit:mockbukkit-v26.3:4.134.0"
val junit = "org.junit.jupiter:junit-jupiter:6.1.3"

dependencies {
    compileOnly(paperFloorApi)
    // InventoryFramework GUI library (same version as pvp-core), shaded below. It is a
    // bundled runtime library, not a server plugin dependency.
    implementation("com.github.stefvanschie.inventoryframework:IF:0.12.2")
    testImplementation(paperFloorApi)
    testImplementation(mockBukkitFloor)
    // InventoryFramework references commons-lang, which Paper provides on a real server
    // but MockBukkit does not bring along.
    testImplementation("commons-lang:commons-lang:2.6")
    testImplementation(junit)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val paper26Test = sourceSets.create("paper26Test") {
    java.setSrcDirs(listOf("src/main/java", "src/paper26Test/java", "src/test/java"))
    resources.setSrcDirs(listOf("src/main/resources", "src/paper26Test/resources", "src/test/resources"))
}

dependencies {
    "paper26TestImplementation"(paper26Api)
    "paper26TestImplementation"("com.github.stefvanschie.inventoryframework:IF:0.12.2")
    "paper26TestImplementation"("commons-lang:commons-lang:2.6")
    "paper26TestImplementation"(mockBukkit26)
    "paper26TestImplementation"(junit)
    "paper26TestRuntimeOnly"("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

dependencyLocking {
    lockAllConfigurations()
}

tasks.processResources {
    val versionForDescriptor = version.toString()
    filesMatching("paper-plugin.yml") { expand("version" to versionForDescriptor) }
}

tasks.named<ProcessResources>("processPaper26TestResources") {
    val versionForDescriptor = version.toString()
    filesMatching("paper-plugin.yml") { expand("version" to versionForDescriptor) }
}

tasks.compileJava { options.encoding = "UTF-8" }
tasks.compileTestJava { options.encoding = "UTF-8" }
tasks.named<JavaCompile>("compilePaper26TestJava") { options.encoding = "UTF-8" }

tasks.test {
    useJUnitPlatform()
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = false }
}

tasks.register<Test>("paper26Test") {
    description = "Compiles the plugin and runs the tests against Paper 26.3."
    group = "verification"
    testClassesDirs = paper26Test.output.classesDirs
    classpath = paper26Test.runtimeClasspath
    useJUnitPlatform()
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = false }
}

tasks.named("check") { dependsOn("paper26Test") }

// The plugin ships InventoryFramework inside a shaded jar. Disable the plain jar: it
// writes the same filename and would otherwise replace the shaded jar (dropping the
// bundled library and relocated classes) during build.
tasks.jar {
    enabled = false
}

tasks.shadowJar {
    archiveClassifier.set("")
    relocate("com.github.stefvanschie.inventoryframework", "com.hizeric.battlegrounds.inventoryframework")
    // Paper targets before 26.1 need the spigot mappings namespace in the manifest.
    manifest {
        attributes["paperweight-mappings-namespace"] = "spigot"
    }
}

tasks.named("build") { dependsOn("shadowJar") }
