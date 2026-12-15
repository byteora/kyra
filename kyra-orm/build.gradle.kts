plugins {
    id("java-library")
}

dependencies {
    api(project(":kyra-core"))
    api("org.slf4j:slf4j-api:2.0.17")
    testImplementation(libs.h2)
    testImplementation(libs.sqlite)
    testRuntimeOnly("org.slf4j:slf4j-simple:2.0.17")
    testAnnotationProcessor(project(":kyra-processor"))
}

tasks.test {
    systemProperty("org.slf4j.simpleLogger.log.org.byteora.kyra.orm.runtime.jdbc.DefaultSqlExecutor", "debug")
}

tasks.compileTestJava {
    options.compilerArgs.add("-Akyra.module=${project.name}")
}
