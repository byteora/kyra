plugins {
    id("java-library")
}

tasks.register<JavaExec>("streamingReportStress") {
    group = "verification"
    description = "Write and verify one million XLSX rows with a 64 MiB heap"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.byteora.kyra.excel.StreamingReportStress")
    maxHeapSize = "64m"
}
