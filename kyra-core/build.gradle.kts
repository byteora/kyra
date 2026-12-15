plugins {
    id("java-library")
}

dependencies {
    testAnnotationProcessor(project(":kyra-processor"))
}

tasks.compileTestJava {
    options.compilerArgs.add("-Akyra.module=${project.name}")
}
