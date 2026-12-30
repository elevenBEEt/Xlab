plugins { id("org.jetbrains.kotlin.jvm") }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies { testImplementation("junit:junit:4.13.2") }

// The tests run the same C++ the phone does, built for this computer
val nativeLibrary = layout.buildDirectory.file("native/libxlab.so")
val nativeForTests = tasks.register<Exec>("nativeForTests") {
    val jdk = System.getProperty("java.home")
    // the others are parts of xlab.cpp
    inputs.dir("src/main/cpp")
    outputs.file(nativeLibrary)
    commandLine(
        "g++", "-std=c++17", "-O3", "-ffast-math", "-Wall", "-Wno-unknown-pragmas", "-shared", "-fPIC", "-pthread", "-I$jdk/include", "-I$jdk/include/linux",
        "src/main/cpp/xlab.cpp", "-o", nativeLibrary.get().asFile.path,
    )
}
tasks.test {
    inputs.files(nativeForTests)
    systemProperty("xlab.native", nativeLibrary.get().asFile.path)
    maxHeapSize = "3g"
}

tasks.register<Exec>("mutationCheck") {
    group = "verification"
    description = "Plant KNEE changes and check that NativeTest and DevelopTest catch them"
    workingDir = rootProject.projectDir
    commandLine("bash", rootProject.file("tools/mutation-check.sh").absolutePath)
}
