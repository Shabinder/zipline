package app.cash.zipline.benchmark

import kotlin.test.Test
import kotlin.test.assertTrue

class ZiplineEngineBenchmarkTest {
  @Test fun sharedRuntimeReducesMultiContextMemory() {
    val mc = ZiplineEngineBenchmark.benchmarkMultiContext(contextCount = 15)
    assertTrue(
      mc.sharedEmptyUsedBytes < mc.standaloneEmptyUsedBytes,
      "Expected shared empty memory (${mc.sharedEmptyUsedBytes}) < standalone (${mc.standaloneEmptyUsedBytes})",
    )
    assertTrue(
      mc.sharedEmptyAllocBytes < mc.standaloneEmptyAllocBytes,
      "Expected shared empty alloc (${mc.sharedEmptyAllocBytes}) < standalone (${mc.standaloneEmptyAllocBytes})",
    )
    assertTrue(
      mc.sharedLoadedUsedBytes < mc.standaloneLoadedUsedBytes,
      "Expected shared loaded memory (${mc.sharedLoadedUsedBytes}) < standalone (${mc.standaloneLoadedUsedBytes})",
    )
  }
}
