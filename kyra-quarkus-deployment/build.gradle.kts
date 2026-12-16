import org.gradle.api.tasks.compile.JavaCompile

plugins {
    id("java-library")
}

val quarkusVersion: String by project

dependencies {
    implementation(project(":kyra-quarkus"))
    implementation("io.quarkus:quarkus-core-deployment:$quarkusVersion")
    implementation("io.quarkus:quarkus-arc-deployment:$quarkusVersion")

    testImplementation(platform("io.quarkus:quarkus-bom:$quarkusVersion"))
    testImplementation("io.quarkus:quarkus-junit5:$quarkusVersion")
    testImplementation("io.quarkus:quarkus-junit5-internal:$quarkusVersion")
    testImplementation("io.quarkus:quarkus-agroal")
    testImplementation("io.quarkus:quarkus-jdbc-h2")
    testImplementation(libs.h2)
    testCompileOnly(project(":kyra-orm-processor"))
    testAnnotationProcessor(project(":kyra-orm-processor"))
}

tasks.javadoc {
    enabled = false
}
tasks.withType<JavaCompile>().configureEach {
    if (name == "compileTestJava") {
        inputs.files(fileTree("src/test/resources/mapper") { include("**/*.xml") })
            .withPropertyName("kyraMapperXml").withPathSensitivity(PathSensitivity.RELATIVE)
        options.compilerArgs.add("-Akyra.mapper=${project.projectDir}/src/test/resources/mapper")
    }
}
