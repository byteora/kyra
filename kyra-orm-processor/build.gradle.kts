plugins {
    id("java-library")
}

dependencies {
    implementation(project(":kyra-core"))
    implementation(project(":kyra-processor-core"))
    implementation(project(":kyra-orm"))
    implementation(libs.asm)
}
