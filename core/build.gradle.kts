plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    testImplementation(kotlin("test"))
}

// Revalidate all distributed sample files when any example changes.
tasks.test { inputs.dir(rootProject.file("examples")) }
