plugins {
    java
}

group = "com.hizeric"
version = "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

val paperFloorApi = "io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT"
val paper26Api = "io.papermc.paper:paper-api:26.3.build.200-stable"
val mockBukkitFloor = "org.mockbukkit.mockbukkit:mockbukkit-v1.21:4.116.3"
val mockBukkit26 = "org.mockbukkit.mockbukkit:mockbukkit-v26.3:4.129.0"
val junit = "org.junit.jupiter:junit-jupiter:6.1.3"

dependencies {
    compileOnly(paperFloorApi)
    testImplementation(paperFloorApi)
    testImplementation(mockBukkitFloor)
    testImplementation(junit)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val paper26Test = sourceSets.create("paper26Test") {
    java.setSrcDirs(listOf("src/main/java", "src/paper26Test/java", "src/test/java"))
    resources.setSrcDirs(listOf("src/main/resources", "src/paper26Test/resources", "src/test/resources"))
}

dependencies {
    "paper26TestImplementation"(paper26Api)
    "paper26TestImplementation"(mockBukkit26)
    "paper26TestImplementation"(junit)
    "paper26TestRuntimeOnly"("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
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
    // The bootstrap commit has no tests yet; later tasks add them.
    failOnNoDiscoveredTests = false
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = false }
}

tasks.named("check") { dependsOn("paper26Test") }
