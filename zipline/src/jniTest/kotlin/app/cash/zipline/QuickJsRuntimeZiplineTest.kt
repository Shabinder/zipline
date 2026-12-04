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
package app.cash.zipline

import app.cash.zipline.testing.EchoRequest
import app.cash.zipline.testing.EchoService
import app.cash.zipline.testing.loadTestingJs
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

class QuickJsRuntimeZiplineTest {

  @Test fun multipleZiplineInstancesShareOneRuntime(): Unit = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    QuickJsRuntime.create().use { runtime ->
      val z1 = Zipline.create(runtime, dispatcher)
      val z2 = Zipline.create(runtime, dispatcher)
      val z3 = Zipline.create(runtime, dispatcher)
      try {
        z1.loadTestingJs()
        z2.loadTestingJs()
        z3.loadTestingJs()

        z1.quickJs.evaluate("testing.app.cash.zipline.testing.prepareJsBridges()")
        z2.quickJs.evaluate("testing.app.cash.zipline.testing.prepareJsBridges()")
        z3.quickJs.evaluate("testing.app.cash.zipline.testing.prepareJsBridges()")

        val s1 = z1.take<EchoService>("helloService")
        val s2 = z2.take<EchoService>("helloService")
        val s3 = z3.take<EchoService>("helloService")

        assertThat(s1.echo(EchoRequest("one")).message).isEqualTo("hello from JavaScript, one")
        assertThat(s2.echo(EchoRequest("two")).message).isEqualTo("hello from JavaScript, two")
        assertThat(s3.echo(EchoRequest("three")).message).isEqualTo("hello from JavaScript, three")

        // Close middle Zipline instance; siblings must continue working cleanly.
        z2.close()
        runtime.gc()

        assertThat(s1.echo(EchoRequest("still-one")).message).isEqualTo("hello from JavaScript, still-one")
        assertThat(s3.echo(EchoRequest("still-three")).message).isEqualTo("hello from JavaScript, still-three")
      } finally {
        z1.close()
        z2.close()
        z3.close()
      }
    }
  }
}
