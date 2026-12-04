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

/**
 * A shared QuickJS `JSRuntime` capable of hosting multiple isolated [QuickJs] contexts
 * (`JSContext`s).
 *
 * Each child context created via [newContext] has its own global object, module scope, call
 * channels, and `FinalizationRegistry`, while sharing the underlying runtime allocator, atom
 * table, GC, and job queue. Closing a child context destroys only that context without affecting
 * sibling contexts. The native `JSRuntime` is destroyed once both this [QuickJsRuntime] and every
 * child context created from it have been closed.
 *
 * Like [QuickJs], a [QuickJsRuntime] and all contexts created from it are NOT thread safe and must
 * be accessed from a single thread (or synchronized externally).
 */
@EngineApi
expect class QuickJsRuntime : AutoCloseable {
  companion object {
    /**
     * Create a new shared QuickJS runtime. Calls to this method **must** be matched with calls to
     * [close] on the returned instance (and on every context created from [newContext]) to avoid
     * leaking native memory.
     */
    fun create(): QuickJsRuntime
  }

  /**
   * Create a new isolated [QuickJs] context hosted inside this runtime.
   *
   * @throws IllegalStateException if this runtime has been closed.
   */
  fun newContext(): QuickJs

  /** Memory usage statistics for the shared QuickJS runtime across all hosted contexts. */
  val memoryUsage: MemoryUsage

  /** Compute current QuickJS memory usage statistics via `JS_ComputeMemoryUsage`. */
  fun computeMemoryUsage(): MemoryUsage

  /** Default is -1. Use -1 for no limit. */
  var memoryLimit: Long

  /** Default is 256 KiB. Use -1 to disable automatic GC. */
  var gcThreshold: Long

  /** Default is 512 KiB. Use 0 to disable the maximum stack size check. */
  var maxStackSize: Long

  /** Manually invoke cycle removal across this shared runtime. */
  fun gc()

  /** Execute all pending JavaScript Promise/microtask jobs queued on this runtime. */
  fun executePendingJobs(): Int

  override fun close()
}
