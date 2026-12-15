import org.gradle.api.tasks.JavaExec

plugins {
    id("java-library")
}

dependencies {
    api(project(":kyra-core"))
    api("tools.jackson.core:jackson-core:3.3.0")
    testImplementation("tools.jackson.core:jackson-databind:3.1.3")
    testImplementation(libs.jmh.core)
    testAnnotationProcessor(project(":kyra-processor"))
    testAnnotationProcessor(libs.jmh.processor)
}

tasks.compileTestJava {
    options.compilerArgs.add("-Akyra.module=${project.name}")
}

tasks.register<JavaExec>("jmh") {
    group = "verification"
    description = "Run JMH benchmarks comparing kyra-json and Jackson"
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.openjdk.jmh.Main")
    if (project.hasProperty("jmhArgs")) {
        @Suppress("UNCHECKED_CAST")
        args((project.property("jmhArgs") as String).split(" ").filter { it.isNotBlank() })
    }
}