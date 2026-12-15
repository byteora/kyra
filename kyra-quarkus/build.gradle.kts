plugins {
    id("java-library")
}

val quarkusVersion: String by project

dependencies {
    api(project(":kyra-orm"))
    api(project(":kyra-json"))

    implementation(platform("io.quarkus:quarkus-bom:$quarkusVersion"))
    implementation("io.quarkus:quarkus-arc")
    implementation("io.quarkus:quarkus-rest")

    testCompileOnly(project(":kyra-processor"))
    testAnnotationProcessor(project(":kyra-processor"))
}

tasks.processResources {
    inputs.property("projectGroup", project.group.toString())
    inputs.property("projectVersion", project.version.toString())
    filesMatching("META-INF/quarkus-extension.properties") {
        expand(
            "projectGroup" to project.group,
            "projectVersion" to project.version
        )
    }
}
