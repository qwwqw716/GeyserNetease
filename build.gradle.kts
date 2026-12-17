plugins {
    id("java")
    id("com.gradleup.shadow") version "9.4.1"
}

group = "nc.geyserext"
version = "2.0.0"

java {
    // Geyser 2.12.x is compiled for and requires Java 21
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

repositories {
    mavenCentral()
    maven("https://repo.opencollab.dev/main/")
    maven("https://repo.opencollab.dev/maven-snapshots/")
}

// Versions pinned to Geyser release 2.12.1, build #1325 (commit a0b56b5f),
// taken from gradle/libs.versions.toml at that commit.
val geyserCoreVersion = "2.12.1-20261208.042628-53"     // org.geysermc.geyser:core 2.12.1-SNAPSHOT, build #1325
val protocolVersion = "3.0.0.Beta15-20261026.210753-2"  // CloudburstMC/Protocol
val raknetVersion = "2.0.0.CR6-20261203.181844-28"      // CloudburstMC/Network (nethernet branch)
val nettyVersion = "4.2.20.Final"

dependencies {
    // Geyser core — provided by the Geyser platform at runtime
    compileOnly("org.geysermc.geyser:core:$geyserCoreVersion") {
        exclude(group = "com.google.code.gson", module = "gson")
        exclude(group = "org.cloudburstmc.netty", module = "netty-transport-raknet")
    }

    // Protocol library — provided by Geyser at runtime
    compileOnly("org.cloudburstmc.protocol:common:$protocolVersion")
    compileOnly("org.cloudburstmc.protocol:bedrock-codec:$protocolVersion")
    compileOnly("org.cloudburstmc.protocol:bedrock-connection:$protocolVersion")

    // RakNet / Netty — provided by Geyser at runtime
    compileOnly("org.cloudburstmc.netty:netty-transport-raknet:$raknetVersion")
    compileOnly("io.netty:netty-transport:$nettyVersion")
    compileOnly("io.netty:netty-buffer:$nettyVersion")
    compileOnly("io.netty:netty-codec:$nettyVersion")
    compileOnly("io.netty:netty-common:$nettyVersion")
    compileOnly("io.netty:netty-handler:$nettyVersion")
    compileOnly("com.google.code.gson:gson:2.10.1")
    compileOnly("it.unimi.dsi:fastutil:8.5.12")
    compileOnly("org.cloudburstmc.math:immutable:2.0")

    // Bundled into shadowJar (implementation)
    implementation("org.yaml:snakeyaml:2.2")
    implementation("com.fasterxml.jackson.core:jackson-annotations:2.17.0")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.17.0")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.17.0")
    implementation("org.bitbucket.b_c:jose4j:0.9.4")
}

tasks.shadowJar {
    archiveFileName = "GeyserNeteaseExtension.jar"
    dependencies {
        include(dependency("org.yaml:snakeyaml:2.2"))
        include(dependency("com.fasterxml.jackson.core:jackson-databind:2.17.0"))
        include(dependency("com.fasterxml.jackson.core:jackson-annotations:2.17.0"))
        include(dependency("com.fasterxml.jackson.core:jackson-core:2.17.0"))
        include(dependency("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.17.0"))
        include(dependency("org.bitbucket.b_c:jose4j:0.9.4"))
    }
    // Strip dependency license files and service descriptors (not needed at runtime)
    exclude("META-INF/LICENSE", "META-INF/NOTICE", "META-INF/*LICENSE*", "META-INF/*NOTICE*",
        "META-INF/thirdparty-LICENSE", "META-INF/maven/**", "META-INF/services/**",
        "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA",
        "META-INF/versions/**/module-info.class")
    relocate("com.fasterxml.jackson", "nc.geyserext.shaded.jackson")
    relocate("org.yaml.snakeyaml", "nc.geyserext.shaded.yaml")
    relocate("org.jose4j", "nc.geyserext.shaded.jose4j")
}

// Self test for the NetEase codecs (plain main, no JUnit): builds every codec against the
// bedrock-codec version Geyser 2.12.1 ships and round-trips a TextPacket.
dependencies {
    testImplementation("org.cloudburstmc.protocol:common:$protocolVersion")
    testImplementation("org.cloudburstmc.protocol:bedrock-codec:$protocolVersion")
    testImplementation("io.netty:netty-buffer:$nettyVersion")
    testImplementation("io.netty:netty-common:$nettyVersion")
    testImplementation("com.google.code.gson:gson:2.10.1")
    testImplementation("it.unimi.dsi:fastutil:8.5.12")
    testImplementation("org.cloudburstmc.math:immutable:2.0")
}

val neteaseCodecSelfTest by tasks.registering(JavaExec::class) {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("nc.geyserext.netease.util.protocol.NeteaseCodecRegistryTest")
}
tasks.named<Test>("test") {
    dependsOn(neteaseCodecSelfTest)
    failOnNoDiscoveredTests = false
}
