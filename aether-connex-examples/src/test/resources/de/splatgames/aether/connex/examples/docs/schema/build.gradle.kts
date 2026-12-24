plugins {
    java
}
repositories {
    mavenCentral()
}

val connex = "de.splatgames.aether.connex:aether-connex"
dependencies {
    implementation(platform("$connex-bom:0.1.0"))
    implementation("$connex-core")
}

// @start region="generate-code-from-a-schema-file-gradle"
val codecGenerator = configurations.create("codecGenerator")

dependencies {
    codecGenerator(platform("$connex-bom:0.1.0"))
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
// @end
