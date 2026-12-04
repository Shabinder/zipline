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
@file:OptIn(ExperimentalForeignApi::class)

package app.cash.zipline

import app.cash.zipline.quickjs.JSContext
import app.cash.zipline.quickjs.JSMemoryUsage
import app.cash.zipline.quickjs.JSRuntime
import app.cash.zipline.quickjs.JS_ComputeMemoryUsage
import app.cash.zipline.quickjs.JS_ExecutePendingJob
import app.cash.zipline.quickjs.JS_FreeRuntime
import app.cash.zipline.quickjs.JS_FreeValue
import app.cash.zipline.quickjs.JS_GetException
import app.cash.zipline.quickjs.JS_GetPropertyStr
import app.cash.zipline.quickjs.JS_IsUndefined
import app.cash.zipline.quickjs.JS_NewContextNoEval
import app.cash.zipline.quickjs.JS_NewRuntime
import app.cash.zipline.quickjs.JS_RunGC
import app.cash.zipline.quickjs.JS_SetGCThreshold
import app.cash.zipline.quickjs.JS_SetInterruptHandler
import app.cash.zipline.quickjs.JS_SetMaxStackSize
import app.cash.zipline.quickjs.JS_SetMemoryLimit
import app.cash.zipline.quickjs.JS_ToCString
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKStringFromUtf8
import kotlinx.cinterop.value

internal class NativeSharedRuntime(
  val runtime: CPointer<JSRuntime>,
) {
  private var refCount = 1
  internal var interruptOwner: QuickJs? = null

  fun retain() {
    refCount++
  }

  fun release() {
    refCount--
    if (refCount == 0) {
      JS_SetInterruptHandler(runtime, null, null)
      JS_FreeRuntime(runtime)
    }
  }

  fun memoryUsage(): MemoryUsage = memScoped {
    val jsMemoryUsage = alloc<JSMemoryUsage>()
    JS_ComputeMemoryUsage(runtime, jsMemoryUsage.ptr)
    MemoryUsage(
      jsMemoryUsage.malloc_count,
      jsMemoryUsage.malloc_size,
      jsMemoryUsage.malloc_limit,
      jsMemoryUsage.memory_used_count,
      jsMemoryUsage.memory_used_size,
      jsMemoryUsage.atom_count,
      jsMemoryUsage.atom_size,
      jsMemoryUsage.str_count,
      jsMemoryUsage.str_size,
      jsMemoryUsage.obj_count,
      jsMemoryUsage.obj_size,
      jsMemoryUsage.prop_count,
      jsMemoryUsage.prop_size,
      jsMemoryUsage.shape_count,
      jsMemoryUsage.shape_size,
      jsMemoryUsage.js_func_count,
      jsMemoryUsage.js_func_size,
      jsMemoryUsage.js_func_code_size,
      jsMemoryUsage.js_func_pc2line_count,
      jsMemoryUsage.js_func_pc2line_size,
      jsMemoryUsage.c_func_count,
      jsMemoryUsage.array_count,
      jsMemoryUsage.fast_array_count,
      jsMemoryUsage.fast_array_elements,
      jsMemoryUsage.binary_object_count,
      jsMemoryUsage.binary_object_size,
    )
  }

  fun executePendingJobs(): Int {
    var executed = 0
    while (true) {
      memScoped {
        val pctx = alloc<CPointerVar<JSContext>>()
        val ret = JS_ExecutePendingJob(runtime, pctx.ptr)
        when {
          ret < 0 -> {
            val ctx = pctx.value
            if (ctx != null) {
              val exceptionValue = JS_GetException(ctx)
              val messageValue = JS_GetPropertyStr(ctx, exceptionValue, "message")
              val stackValue = JS_GetPropertyStr(ctx, exceptionValue, "stack")
              val message = JS_ToCString(
                ctx,
                messageValue.takeUnless { JS_IsUndefined(messageValue) != 0 } ?: exceptionValue,
              )?.toKStringFromUtf8() ?: ""
              JS_FreeValue(ctx, messageValue)
              val stack = JS_ToCString(ctx, stackValue)?.toKStringFromUtf8() ?: ""
              JS_FreeValue(ctx, stackValue)
              JS_FreeValue(ctx, exceptionValue)
              throw QuickJsException(message, stack)
            }
            return -1
          }
          ret == 0 -> return executed
          else -> executed++
        }
      }
    }
  }
}

@EngineApi
actual class QuickJsRuntime private constructor(
  private val sharedRuntime: NativeSharedRuntime,
) : AutoCloseable {
  actual companion object {
    actual fun create(): QuickJsRuntime {
      val runtime = JS_NewRuntime() ?: throw OutOfMemoryError()
      return QuickJsRuntime(NativeSharedRuntime(runtime)).apply {
        memoryLimit = -1L
        gcThreshold = 256L * 1024L
        maxStackSize = 512L * 1024L
      }
    }
  }

  private var closed = false

  actual fun newContext(): QuickJs {
    checkNotClosed()
    sharedRuntime.retain()
    val context = JS_NewContextNoEval(sharedRuntime.runtime)
    if (context == null) {
      sharedRuntime.release()
      throw OutOfMemoryError()
    }
    return QuickJs.fromSharedRuntime(
      sharedRuntime = sharedRuntime,
      context = context,
      initialMemoryLimit = memoryLimit,
      initialGcThreshold = gcThreshold,
      initialMaxStackSize = maxStackSize,
    )
  }

  actual val memoryUsage: MemoryUsage
    get() {
      checkNotClosed()
      return sharedRuntime.memoryUsage()
    }

  actual fun computeMemoryUsage(): MemoryUsage = memoryUsage

  actual var memoryLimit: Long = -1L
    set(value) {
      checkNotClosed()
      field = value
      JS_SetMemoryLimit(sharedRuntime.runtime, value.convert())
    }

  actual var gcThreshold: Long = -1L
    set(value) {
      checkNotClosed()
      field = value
      JS_SetGCThreshold(sharedRuntime.runtime, value.convert())
    }

  actual var maxStackSize: Long = -1L
    set(value) {
      checkNotClosed()
      field = value
      JS_SetMaxStackSize(sharedRuntime.runtime, value.convert())
    }

  actual fun gc() {
    checkNotClosed()
    JS_RunGC(sharedRuntime.runtime)
  }

  actual fun executePendingJobs(): Int {
    checkNotClosed()
    return sharedRuntime.executePendingJobs()
  }

  actual override fun close() {
    if (!closed) {
      closed = true
      sharedRuntime.release()
    }
  }

  private fun checkNotClosed() {
    check(!closed) { "QuickJsRuntime was closed" }
  }
}
