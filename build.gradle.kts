plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.jvm") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}

// Guardrails: they read the source of both modules and run with every `lint`, see app/build.gradle.kts
val sources = files("app/src/main", "core/src/main")
val detektTool = toolClasspath("detektTool", "io.gitlab.arturbosch.detekt:detekt-cli:1.23.8")
val ktlintTool = toolClasspath("ktlintTool", "com.pinterest.ktlint:ktlint-cli:1.8.0")

fun toolClasspath(name: String, library: String) = configurations.create(name) {
    isCanBeConsumed = false
    attributes {
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
    }
}.also { dependencies.add(name, library) }

fun JavaExec.detekt(vararg more: String) {
    group = "verification"
    classpath = detektTool
    mainClass = "io.gitlab.arturbosch.detekt.cli.Main"
    args("--input", "app/src/main,core/src/main", "--config", "config/detekt/detekt.yml", "--baseline", "config/detekt/baseline.xml", *more)
}

tasks.register<JavaExec>("detekt") {
    description = "Finds code that is too long, too tangled or unclear and was not so before"
    val report = layout.buildDirectory.file("reports/detekt.txt")
    inputs.files(sources, "config/detekt")
    outputs.file(report)
    detekt("--report", "txt:${report.get().asFile}")
}
tasks.register<JavaExec>("detektBaseline") {
    description = "Accepts everything Detekt finds now. Only for code that was moved or became better"
    detekt("--create-baseline")
}
tasks.register<JavaExec>("ktlint") {
    group = "verification"
    description = "Checks the style of all Kotlin files"
    val report = layout.buildDirectory.file("reports/ktlint.txt")
    val code = fileTree(rootDir) { include("*.kts", "*/*.kts", "app/src/**/*.kt", "core/src/**/*.kt") }
    inputs.files(code, ".editorconfig")
    outputs.file(report)
    classpath = ktlintTool
    mainClass = "com.pinterest.ktlint.Main"
    args("--reporter=plain", "--reporter=plain,output=${report.get().asFile}", "*.kts", "*/*.kts", "app/src/**/*.kt", "core/src/**/*.kt")
}
tasks.register<Exec>("checkRules") {
    group = "verification"
    description = "Checks what became worse since origin/main: length of files and lines, !!, empty catch"
    commandLine("python3", "tools/check_rules.py", "--diff", "--base", "origin/main")
}
