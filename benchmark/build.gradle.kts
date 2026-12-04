plugins {
  kotlin("jvm")
  application
}

dependencies {
  implementation(projects.zipline)
  testImplementation(kotlin("test"))
  testImplementation(libs.junit)
}

kotlin {
  compilerOptions {
    freeCompilerArgs.add("-opt-in=app.cash.zipline.EngineApi")
  }
}

application {
  mainClass.set("app.cash.zipline.benchmark.ZiplineEngineBenchmarkKt")
}
