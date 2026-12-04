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

import app.cash.zipline.internal.log
import java.io.Closeable

@EngineApi
actual class QuickJsRuntime private constructor(
  private var runtime: Long,
) : AutoCloseable,
  Closeable {
  actual companion object {
    init {
      loadNativeLibrary()
    }

    @JvmStatic
    actual fun create(): QuickJsRuntime {
      val runtime = createRuntime()
      if (runtime == 0L) {
        throw OutOfMemoryError("Cannot create QuickJsRuntime instance")
      }
      return QuickJsRuntime(runtime).apply {
        memoryLimit = -1L
        gcThreshold = 256L * 1024L
        maxStackSize = 512L * 1024L
      }
    }

    @JvmStatic
    private external fun createRuntime(): Long
  }

  actual fun newContext(): QuickJs {
    val contextPtr = createContext(runtime)
    if (contextPtr == 0L) {
      throw OutOfMemoryError("Cannot create QuickJs context in shared runtime")
    }
    return QuickJs.fromSharedRuntime(
      context = contextPtr,
      initialMemoryLimit = memoryLimit,
      initialGcThreshold = gcThreshold,
      initialMaxStackSize = maxStackSize,
    )
  }

  actual val memoryUsage: MemoryUsage
    get() = memoryUsage(runtime) ?: throw AssertionError()

  actual fun computeMemoryUsage(): MemoryUsage = memoryUsage

  actual var memoryLimit: Long = -1L
    set(value) {
      field = value
      setMemoryLimit(runtime, value)
    }

  actual var gcThreshold: Long = -1L
    set(value) {
      field = value
      setGcThreshold(runtime, value)
    }

  actual var maxStackSize: Long = -1L
    set(value) {
      field = value
      setMaxStackSize(runtime, value)
    }

  actual fun gc() {
    gc(runtime)
  }

  actual fun executePendingJobs(): Int {
    return executePendingJobs(runtime)
  }

  actual override fun close() {
    val runtimeToClose = runtime
    if (runtimeToClose != 0L) {
      runtime = 0L
      destroyRuntime(runtimeToClose)
    }
  }

  protected fun finalize() {
    if (runtime != 0L) {
      log("warn", "QuickJsRuntime instance leaked!", null)
    }
  }

  private external fun destroyRuntime(runtime: Long)
  private external fun createContext(runtime: Long): Long
  private external fun memoryUsage(runtime: Long): MemoryUsage?
  private external fun setMemoryLimit(runtime: Long, limit: Long)
  private external fun setGcThreshold(runtime: Long, gcThreshold: Long)
  private external fun setMaxStackSize(runtime: Long, stackSize: Long)
  private external fun gc(runtime: Long)
  private external fun executePendingJobs(runtime: Long): Int
}
