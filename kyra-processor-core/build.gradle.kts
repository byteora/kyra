plugins {
    id("java-library")
}

dependencies {
    implementation(project(":kyra-core"))
    implementation(libs.asm)
}
