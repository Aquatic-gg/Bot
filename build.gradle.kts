plugins {
    alias(libs.plugins.kotlin.jvm)
    application
    id("gg.aquatic.testimpact") version "0.2.0"
}

kotlin {
    jvmToolchain(25)
}

application {
    mainClass.set("gg.aquatic.bot.MainKt")
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.jda)
    implementation(libs.jda.ktx)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.html.builder)
    implementation(libs.ktor.client.cio)
    implementation(libs.exposed.core)
    implementation(libs.exposed.jdbc)
    implementation(libs.exposed.java.time)
    implementation(libs.exposed.shift)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.hikari)
    implementation(libs.postgresql)
    implementation(libs.snakeyaml.engine)
    implementation(libs.slf4j.api)
    implementation(libs.logback.classic)

    testImplementation(platform(libs.junit.bom))
    testImplementation(kotlin("test"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.mockk)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.exposed.shift.testing)
    testImplementation(libs.junit.platform.launcher)
}

fun resourceIndex(taskName: String, directory: String, description: String): TaskProvider<Task> {
    val sourceDir = layout.projectDirectory.dir("src/main/resources/$directory").asFile
    val outDir = layout.buildDirectory.dir("generated/$directory-index").get().asFile
    return tasks.register(taskName) {
        this.description = description
        inputs.files(fileTree(sourceDir))
        outputs.dir(outDir)
        doLast {
            val names = sourceDir.listFiles().orEmpty().filter { it.isFile }.map { it.name }.sorted()
            val index = File(outDir, "$directory/index.txt")
            index.parentFile.mkdirs()
            index.writeText(names.joinToString("") { "$it\n" }, Charsets.UTF_8)
        }
    }
}

val faqIndex = resourceIndex("faqIndex", "faq", "Lists the bundled FAQ files in faq/index.txt, because a jar cannot list a classpath directory.")
val logRuleIndex = resourceIndex("logRuleIndex", "log-rules", "Lists the bundled log rule files in log-rules/index.txt, because a jar cannot list a classpath directory.")

sourceSets.main {
    resources.srcDir(faqIndex)
    resources.srcDir(logRuleIndex)
}

tasks.jar {
    manifest {
        attributes("Implementation-Version" to project.version)
    }
}

tasks.test {
    useJUnitPlatform {
        excludeTags("integration", "benchmark")
    }
}

val integrationTest by tasks.registering(Test::class) {
    description = "Runs the tests tagged integration; they need Docker."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("integration")
    }
    shouldRunAfter(tasks.test)
}
