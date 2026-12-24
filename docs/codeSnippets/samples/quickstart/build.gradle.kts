plugins {
    application
}

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

val connex = "de.splatgames.aether.connex:aether-connex"

dependencies {
    implementation(platform("$connex-bom:0.1.0"))
    implementation("$connex-core")
    testImplementation("$connex-testkit")
}

application {
    mainClass = "FirstPacket"
}
