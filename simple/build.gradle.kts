import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.compile.JavaCompile

plugins {
    id("java-library")
}

dependencies {
    compileOnly(libs.lombok)
    annotationProcessor(libs.lombok)
    implementation(project(":kyra-orm"))
    annotationProcessor(project(":kyra-orm-processor"))

    testImplementation(project(":kyra-excel"))
    testImplementation(libs.h2)
    testImplementation("org.mybatis:mybatis:3.5.19")
    testImplementation("com.baomidou:mybatis-plus-core:3.5.16")
    testImplementation("org.jooq:jooq:3.20.12")
    testImplementation("org.babyfish.jimmer:jimmer-sql:0.10.6")
    testImplementation("com.fasterxml.jackson.core:jackson-databind:2.21.0")
    testImplementation(libs.jmh.core)
    testRuntimeOnly("org.slf4j:slf4j-simple:2.0.17")
    testAnnotationProcessor(project(":kyra-orm-processor"))
    testAnnotationProcessor("org.babyfish.jimmer:jimmer-apt:0.10.6")
    testAnnotationProcessor(libs.jmh.processor)
}

tasks.withType<JavaCompile>().configureEach {
    inputs.files(fileTree("src/main/resources/mapper") { include("**/*.xml") })
        .withPropertyName("kyraMapperXml").withPathSensitivity(PathSensitivity.RELATIVE)
    options.compilerArgs.add("-Akyra.mapper=${project.projectDir}/src/main/resources/mapper")
}

tasks.register<JavaExec>("jmh") {
    group = "verification"
    description = "Run JMH benchmarks for the simple module"
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.openjdk.jmh.Main")
}
