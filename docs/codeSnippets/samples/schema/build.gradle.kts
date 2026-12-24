plugins {
    java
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
val connexVersion = "0.1.0"
val codecGenerator = configurations.create("codecGenerator")

dependencies {
    implementation(platform("$connex-bom:$connexVersion"))
    implementation("$connex-core")
    codecGenerator(platform("$connex-bom:$connexVersion"))
    codecGenerator("$connex-apt")
    codecGenerator("$connex-api")
}

val generateCodecs = tasks.register<Exec>("generateCodecs") {
    val output = layout.buildDirectory.dir("generated/connex")
    val schema = "src/main/connex/station.connex"
    val program = "src/build/SchemaCompiler.java"
    inputs.files(schema, program)
    outputs.dir(output)
    commandLine(
        "java", "-cp", codecGenerator.asPath, program,
        output.get().asFile.path, schema
    )
}

sourceSets.main {
    java.srcDir(generateCodecs)
}
