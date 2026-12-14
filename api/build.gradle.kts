plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.openapi.generator")
}

kotlin { jvmToolchain(21) }

// `make generate` copies the output into src/main/kotlin; `make drift` diffs the two.
openApiGenerate {
    generatorName = "kotlin"
    inputSpec = rootProject.file("openapi.yaml")
    outputDir = layout.buildDirectory.dir("openapi")
    cleanupOutput = true
    packageName = "enterprises.legitimate.rabbitears.api"
    library = "jvm-okhttp4"
    // The stock enum template throws on an unknown integer enum value despite enumUnknownDefaultCase.
    templateDir = layout.projectDirectory.dir("templates")
    configOptions =
        mapOf(
            "serializationLibrary" to "kotlinx_serialization",
            "dateLibrary" to "java8",
            // A value a newer server adds decodes to unknown_default_open_api instead of failing.
            "enumUnknownDefaultCase" to "true",
        )
    // Ids are opaque to the app, kept as the server's canonical text. An untyped schema, such as a
    // queued write's request body, is any JSON the server takes.
    typeMappings = mapOf("UUID" to "kotlin.String", "AnyType" to "JsonElement")
    importMappings = mapOf("JsonElement" to "kotlinx.serialization.json.JsonElement")
    // Untyped in the spec: an SQLite value, which only a JSON element carries as it is. A schema that
    // only names another generates an empty class, so each names its target here.
    schemaMappings =
        mapOf(
            "SyncScalar" to "kotlinx.serialization.json.JsonElement",
            "PlaylistKind" to "enterprises.legitimate.rabbitears.api.models.LibraryKind",
            "WatchTogetherKind" to "enterprises.legitimate.rabbitears.api.models.VideoTitleKind",
        )
    // An inline enum named Encoder would shadow kotlinx Encoder in its generated serializer.
    nameMappings = mapOf("encoder" to "encoderKind")
    generateApiDocumentation = false
    generateModelDocumentation = false
    generateApiTests = false
    generateModelTests = false
}

dependencies {
    api("com.squareup.okhttp3:okhttp:5.5.1")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
}
