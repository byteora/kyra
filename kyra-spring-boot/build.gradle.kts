plugins {
    id("java-library")
}

dependencies {
    api(project(":kyra-orm"))
    api(project(":kyra-json"))
    val bootBom = "org.springframework.boot:spring-boot-dependencies:4.0.0"
    implementation(platform(bootBom))
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("org.springframework:spring-jdbc")

    compileOnly("org.springframework:spring-web")
    compileOnly("org.springframework.boot:spring-boot-configuration-processor")
    annotationProcessor(platform(bootBom))
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
    compileOnly(libs.lombok)
    annotationProcessor(libs.lombok)
    testImplementation(libs.h2)
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework:spring-web")
    testCompileOnly(project(":kyra-orm-processor"))
    testAnnotationProcessor(project(":kyra-orm-processor"))
}

tasks.compileTestJava {
    inputs.files(fileTree("src/test/resources/mapper") { include("**/*.xml") })
        .withPropertyName("kyraMapperXml").withPathSensitivity(PathSensitivity.RELATIVE)
    doFirst {
        mkdir(layout.projectDirectory.dir("src/test/resources/mapper"))
    }
    options.compilerArgs.add("-Akyra.module=${project.name}")
    options.compilerArgs.add("-Akyra.mapper=${project.projectDir}/src/test/resources/mapper")
}
