plugins {
    `java-platform`
}

dependencies {
    constraints {
        api(project(":kyra-core"))
        api(project(":kyra-processor-core"))
        api(project(":kyra-processor"))
        api(project(":kyra-orm"))
        api(project(":kyra-orm-processor"))
        api(project(":kyra-json"))
        api(project(":kyra-excel"))
        api(project(":kyra-spring-boot"))
        api(project(":kyra-quarkus"))
        api(project(":kyra-quarkus-deployment"))
    }
}
