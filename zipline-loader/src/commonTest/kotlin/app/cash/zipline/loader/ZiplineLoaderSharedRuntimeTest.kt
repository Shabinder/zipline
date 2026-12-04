/*
 * Copyright (C) 2026 SoundBound / Block, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package app.cash.zipline.loader

import app.cash.zipline.EngineApi
import app.cash.zipline.QuickJsRuntime
import app.cash.zipline.loader.internal.getApplicationManifestFileName
import app.cash.zipline.loader.testing.LoaderTestFixtures
import app.cash.zipline.loader.testing.LoaderTestFixtures.Companion.createRelativeManifest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking

@OptIn(EngineApi::class, ExperimentalCoroutinesApi::class)
class ZiplineLoaderSharedRuntimeTest {
  private val tester = LoaderTester()
  private val testFixtures = LoaderTestFixtures()

  @BeforeTest
  fun setUp() {
    tester.beforeTest()
  }

  @AfterTest
  fun tearDown() {
    tester.afterTest()
  }

  private fun createModuleJs(serviceName: String, initialCounter: Int, step: Int): String = """
    (function (root, factory) {
      if (typeof define === 'function' && define.amd)
        define(['exports'], factory);
      else if (typeof exports === 'object')
        factory(module.exports);
      else
        root.zipline_main = factory(typeof zipline_main === 'undefined' ? {} : zipline_main);
    }(this, function (_) {
      function ziplineMain() {
        globalThis.serviceName = '$serviceName';
        globalThis.counter = $initialCounter;
        globalThis.invokeService = function(arg) {
          globalThis.counter += $step;
          return globalThis.serviceName + ':' + arg + ':' + globalThis.counter;
        };
      }
      var ${'$'}zipline = _.zipline || (_.zipline = {});
      ${'$'}zipline.ziplineMain = ziplineMain;
      return _;
    }));
  """.trimIndent()

  @Test
  fun loadOnceAppsShareRuntimeWithIsolationAndIndependentClose() = runBlocking {
    val baseUrl = "https://example.com/shared"
    val appAFile = testFixtures.createZiplineFile(
      createModuleJs(serviceName = "app-a", initialCounter = 10, step = 1),
      "appA.js",
    )
    val appBFile = testFixtures.createZiplineFile(
      createModuleJs(serviceName = "app-b", initialCounter = 100, step = 5),
      "appB.js",
    )
    val appAManifest = createRelativeManifest("appA", appAFile.sha256())
    val appBManifest = createRelativeManifest("appB", appBFile.sha256())
    val appAManifestUrl = "$baseUrl/a/${getApplicationManifestFileName("appA")}"
    val appBManifestUrl = "$baseUrl/b/${getApplicationManifestFileName("appB")}"

    tester.httpClient.filePathToByteString = mapOf(
      appAManifestUrl to appAManifest.manifestBytes,
      "$baseUrl/a/appA.zipline" to appAFile,
      appBManifestUrl to appBManifest.manifestBytes,
      "$baseUrl/b/appB.zipline" to appBFile,
    )

    tester.loader.concurrentDownloads = 5
    QuickJsRuntime.create().use { runtime ->
      val sharedLoader = tester.loader.withSharedRuntime(runtime)
      assertEquals(5, sharedLoader.concurrentDownloads)

      val resultA = sharedLoader.loadOnce(
        applicationName = "appA",
        freshnessChecker = DefaultFreshnessCheckerNotFresh,
        manifestUrl = appAManifestUrl,
      )
      val resultB = sharedLoader.loadOnce(
        applicationName = "appB",
        freshnessChecker = DefaultFreshnessCheckerNotFresh,
        manifestUrl = appBManifestUrl,
      )

      val ziplineA = assertIs<LoadResult.Success>(resultA).zipline
      val ziplineB = assertIs<LoadResult.Success>(resultB).zipline

      try {
        // Both apps run isolated JS globals/functions on the shared runtime.
        assertEquals("app-a:ping:11", ziplineA.quickJs.evaluate("globalThis.invokeService('ping')"))
        assertEquals("app-b:pong:105", ziplineB.quickJs.evaluate("globalThis.invokeService('pong')"))
        assertEquals("app-a", ziplineA.quickJs.evaluate("globalThis.serviceName"))
        assertEquals("app-b", ziplineB.quickJs.evaluate("globalThis.serviceName"))

        // Closing app A leaves app B 100% functional on the same runtime.
        ziplineA.close()
        runtime.gc()

        assertEquals(
          "app-b:after-close:110",
          ziplineB.quickJs.evaluate("globalThis.invokeService('after-close')"),
        )
        assertTrue(runtime.computeMemoryUsage().memoryUsedSize > 0L)
      } finally {
        ziplineA.close()
        ziplineB.close()
      }
    }
  }

  @Test
  fun failedLoadOnSharedRuntimeDoesNotBreakSiblingApp() = runBlocking {
    val baseUrl = "https://example.com/shared-fail"
    val healthyFile = testFixtures.createZiplineFile(
      createModuleJs(serviceName = "healthy", initialCounter = 0, step = 1),
      "healthy.js",
    )
    val failingFile = testFixtures.createZiplineFile(
      createModuleJs(serviceName = "failing", initialCounter = 0, step = 1),
      "failing.js",
    )
    val healthyManifest = createRelativeManifest("healthy", healthyFile.sha256())
    val failingManifest = createRelativeManifest("failing", failingFile.sha256())
    val healthyUrl = "$baseUrl/healthy/${getApplicationManifestFileName("healthy")}"
    val failingUrl = "$baseUrl/failing/${getApplicationManifestFileName("failing")}"

    tester.httpClient.filePathToByteString = mapOf(
      healthyUrl to healthyManifest.manifestBytes,
      "$baseUrl/healthy/healthy.zipline" to healthyFile,
      failingUrl to failingManifest.manifestBytes,
      "$baseUrl/failing/failing.zipline" to failingFile,
    )

    QuickJsRuntime.create().use { runtime ->
      val sharedLoader = tester.loader.withSharedRuntime(runtime)
      val healthy = assertIs<LoadResult.Success>(
        sharedLoader.loadOnce(
          applicationName = "healthy",
          freshnessChecker = DefaultFreshnessCheckerNotFresh,
          manifestUrl = healthyUrl,
        ),
      ).zipline

      try {
        val failure = sharedLoader.loadOnce(
          applicationName = "failing",
          freshnessChecker = DefaultFreshnessCheckerNotFresh,
          manifestUrl = failingUrl,
          initializer = { error("intentional initializer failure") },
        )
        assertIs<LoadResult.Failure>(failure)
        runtime.gc()
        assertEquals("healthy:ok:1", healthy.quickJs.evaluate("globalThis.invokeService('ok')"))
      } finally {
        healthy.close()
      }
    }
  }
}
