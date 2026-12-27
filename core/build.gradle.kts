plugins { kotlin("jvm") }
kotlin { jvmToolchain(17) }
dependencies { testImplementation("junit:junit:4.13.2") }
tasks.test { testLogging { events("passed", "skipped", "failed") } }

tasks.register<JavaExec>("benchmarkDecoder") {
    group = "verification"
    description = "Measure exact payload recovery on simulated images or a local capture manifest."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.colorcode.core.DecoderBenchmarkKt")
    systemProperty("java.awt.headless", "true")
    maxHeapSize = "512m"
}
