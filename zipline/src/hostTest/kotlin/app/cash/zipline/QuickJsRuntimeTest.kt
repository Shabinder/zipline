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

import assertk.assertThat
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.startsWith
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QuickJsRuntimeTest {

  @Test fun contextsAreIsolatedInsideSharedRuntime() {
    QuickJs.createSharedRuntime().use { runtime ->
      val ctxA = runtime.newContext()
      val ctxB = runtime.newContext()
      try {
        ctxA.evaluate("globalThis.secret = 'fromA'; Array.prototype.customTag = 'A';")
        ctxB.evaluate("globalThis.secret = 'fromB';")

        assertEquals("fromA", ctxA.evaluate("globalThis.secret"))
        assertEquals("fromB", ctxB.evaluate("globalThis.secret"))
        assertEquals("A", ctxA.evaluate("[].customTag"))
        assertNull(ctxB.evaluate("[].customTag"))
      } finally {
        ctxA.close()
        ctxB.close()
      }
    }
  }

  @Test fun closingOneContextDoesNotAffectSiblings() {
    QuickJsRuntime.create().use { runtime ->
      val ctx1 = runtime.newContext()
      val ctx2 = runtime.newContext()
      val ctx3 = runtime.newContext()

      ctx1.evaluate("globalThis.v = 1;")
      ctx2.evaluate("globalThis.v = 2;")
      ctx3.evaluate("globalThis.v = 3;")

      ctx2.close()
      assertFailsWith<IllegalStateException> { ctx2.evaluate("1 + 1") }

      assertEquals(1, ctx1.evaluate("globalThis.v"))
      assertEquals(3, ctx3.evaluate("globalThis.v"))
      runtime.gc()
      assertEquals(1, ctx1.evaluate("globalThis.v"))
      assertEquals(3, ctx3.evaluate("globalThis.v"))

      ctx1.close()
      assertEquals(3, ctx3.evaluate("globalThis.v"))
      ctx3.close()
    }
  }

  @Test fun closingRuntimeBeforeChildContextsKeepsChildrenAlive() {
    val runtime = QuickJsRuntime.create()
    val ctxA = runtime.newContext()
    val ctxB = runtime.newContext()

    ctxA.evaluate("globalThis.x = 40;")
    ctxB.evaluate("globalThis.y = 2;")

    // Close the runtime handle first; refcounting must keep JSRuntime alive until children close.
    runtime.close()
    assertFailsWith<IllegalStateException> { runtime.newContext() }

    assertEquals(42, ctxA.evaluate("globalThis.x + 2"))
    assertEquals(42, ctxB.evaluate("globalThis.y + 40"))

    ctxA.close()
    assertEquals(42, ctxB.evaluate("globalThis.y + 40"))
    ctxB.close()
  }

  @Test fun finalizationRegistryAcrossClosedChildContextDoesNotCrash() {
    QuickJsRuntime.create().use { runtime ->
      val ctxA = runtime.newContext()
      val ctxB = runtime.newContext()
      try {
        // Register a cyclic object with FinalizationRegistry in ctxA, then close ctxA without GC.
        ctxA.evaluate(
          """
          var reg = new FinalizationRegistry(function(v) { globalThis.finalized = v; });
          (function() {
            var a = {};
            var b = { a: a };
            a.b = b;
            reg.register(a, 'cycle');
          })();
          """.trimIndent(),
        )
        ctxA.close()

        // Force full cycle-collecting GC from sibling context B; must not dereference freed ctxA.
        ctxB.gc()
        assertEquals("ok", ctxB.evaluate("'ok'"))
      } finally {
        ctxB.close()
      }
    }
  }

  @Test fun interruptHandlerClearedWhenOwningChildContextCloses() {
    QuickJsRuntime.create().use { runtime ->
      runtime.maxStackSize = 2 * 1024 * 1024L
      val ctxA = runtime.newContext()
      val ctxB = runtime.newContext()
      try {
        ctxA.evaluate("function fib(n) { return n < 2 ? 1 : fib(n - 1) + fib(n - 2); }")
        ctxB.evaluate("function fib(n) { return n < 2 ? 1 : fib(n - 1) + fib(n - 2); }")

        ctxA.interruptHandler = object : InterruptHandler {
          override fun poll(): Boolean = true
        }
        val err = assertFailsWith<QuickJsException> { ctxA.evaluate("fib(20)") }
        assertThat(err.message!!).startsWith("interrupted")

        // Closing ctxA must clear the runtime interrupt handler so ctxB runs cleanly.
        ctxA.close()
        assertEquals(10946, ctxB.evaluate("fib(20)"))
      } finally {
        ctxB.close()
      }
    }
  }

  @Test fun bytecodeCrossCompatibilityBetweenStandaloneAndSharedContext() {
    val bytecode = QuickJs.create().use { standalone ->
      standalone.compile("function greet(n) { return 'hi ' + n; } greet('zipline');", "compat.js")
    }
    QuickJsRuntime.create().use { runtime ->
      runtime.newContext().use { child ->
        assertEquals("hi zipline", child.execute(bytecode))
      }
    }
  }

  @Test fun computeMemoryUsageAndFifteenContextsUseLessMemoryWhenShared() {
    val count = 15

    val standalone = List(count) { QuickJs.create() }
    val standaloneUsed = standalone.sumOf { it.computeMemoryUsage().memoryUsedSize }
    val standaloneAlloc = standalone.sumOf { it.computeMemoryUsage().memoryAllocatedSize }
    standalone.forEach { it.close() }

    val sharedUsed: Long
    val sharedAlloc: Long
    QuickJsRuntime.create().use { runtime ->
      val children = List(count) { runtime.newContext() }
      val usage = runtime.computeMemoryUsage()
      sharedUsed = usage.memoryUsedSize
      sharedAlloc = usage.memoryAllocatedSize
      assertEquals(usage.memoryUsedSize, children[0].computeMemoryUsage().memoryUsedSize)
      children.forEach { it.close() }
    }

    assertThat(sharedUsed).isGreaterThan(0L)
    assertThat(sharedUsed).isLessThan(standaloneUsed)
    assertThat(sharedAlloc).isLessThan(standaloneAlloc)
    assertTrue(
      standaloneAlloc > sharedAlloc,
      "Expected 15 shared contexts ($sharedAlloc B) to allocate less than 15 standalone ($standaloneAlloc B)",
    )
  }
}
