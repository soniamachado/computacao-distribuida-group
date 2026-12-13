import java.util.zip.ZipFile

plugins {
    application
}

application {
    mainClass.set("isel.cd.scheduler.SchedulerMain")
}

dependencies {
    implementation(project(":contracts"))
    implementation(files("libs/spread-5.0.1.jar"))
    implementation("com.rabbitmq:amqp-client:5.21.0")
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("io.grpc:grpc-netty-shaded:1.68.1")
    implementation("io.grpc:grpc-protobuf:1.68.1")
    implementation("io.grpc:grpc-stub:1.68.1")
    compileOnly("javax.annotation:javax.annotation-api:1.3.2")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.3")
}

// Várias bibliotecas gRPC trazem ficheiros META-INF/services com o mesmo nome
// (ex.: io.grpc.LoadBalancerProvider em grpc-core e grpc-util). Com
// DuplicatesStrategy.EXCLUDE só o primeiro entraria no jar e perder-se-ia o
// "pick_first" (erro "Panic! This is a bug!"). Esta tarefa junta o conteúdo de
// todos esses ficheiros, e o jar usa a versão junta.
val mergeServiceFiles by tasks.registering {
    val runtime = configurations.runtimeClasspath
    val outDir = layout.buildDirectory.dir("merged-services")
    inputs.files(runtime)
    outputs.dir(outDir)
    doLast {
        val servicesDir = outDir.get().asFile.resolve("META-INF/services")
        servicesDir.deleteRecursively()
        servicesDir.mkdirs()
        val merged = sortedMapOf<String, LinkedHashSet<String>>()
        runtime.get().filter { it.name.endsWith(".jar") }.forEach { jar ->
            ZipFile(jar).use { zip ->
                zip.entries().asSequence()
                    .filter { !it.isDirectory && it.name.startsWith("META-INF/services/") }
                    .forEach { entry ->
                        val lines = zip.getInputStream(entry).bufferedReader().readLines()
                            .map { it.substringBefore('#').trim() }
                            .filter { it.isNotEmpty() }
                        merged.getOrPut(entry.name.removePrefix("META-INF/services/")) { linkedSetOf() }.addAll(lines)
                    }
            }
        }
        merged.forEach { (name, lines) ->
            servicesDir.resolve(name).writeText(lines.joinToString("\n", postfix = "\n"))
        }
    }
}

tasks.jar {
    archiveFileName.set("scheduler.jar")
    manifest {
        attributes["Main-Class"] = "isel.cd.scheduler.SchedulerMain"
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn(mergeServiceFiles)
    from(layout.buildDirectory.dir("merged-services"))
    from({
        configurations.runtimeClasspath.get().filter { it.name.endsWith(".jar") }.map { zipTree(it) }
    }) {
        exclude("META-INF/services/**")
    }
}
tasks.test {
    useJUnitPlatform()
}
