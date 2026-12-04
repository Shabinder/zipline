/*
 * Copyright (C) 2021 Square, Inc.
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
@file:OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)

package app.cash.zipline

import app.cash.zipline.internal.bridge.CallChannel
import app.cash.zipline.internal.bridge.INBOUND_CHANNEL_NAME
import app.cash.zipline.internal.bridge.OUTBOUND_CHANNEL_NAME
import io.github.shabinder.quickJsVersion
import app.cash.zipline.quickjs.JSCFunctionListEntry
import app.cash.zipline.quickjs.JSClassDef
import app.cash.zipline.quickjs.JSClassIDVar
import app.cash.zipline.quickjs.JSContext
import app.cash.zipline.quickjs.JSMemoryUsage
import app.cash.zipline.quickjs.JSRuntime
import app.cash.zipline.quickjs.JSValue
import app.cash.zipline.quickjs.JS_AddGlobalThisGc
import app.cash.zipline.quickjs.JS_ComputeMemoryUsage
import app.cash.zipline.quickjs.JS_EVAL_FLAG_COMPILE_ONLY
import app.cash.zipline.quickjs.JS_EVAL_FLAG_STRICT
import app.cash.zipline.quickjs.JS_Eval
import app.cash.zipline.quickjs.JS_EvalFunction
import app.cash.zipline.quickjs.JS_ExecutePendingJob
import app.cash.zipline.quickjs.JS_FreeAtom
import app.cash.zipline.quickjs.JS_FreeCString
import app.cash.zipline.quickjs.JS_FreeContext
import app.cash.zipline.quickjs.JS_FreeRuntime
import app.cash.zipline.quickjs.JS_FreeValue
import app.cash.zipline.quickjs.JS_GetException
import app.cash.zipline.quickjs.JS_GetGlobalObject
import app.cash.zipline.quickjs.JS_TYPED_ARRAY_INT8
import app.cash.zipline.quickjs.JsTakeResultBuffersFunction
import app.cash.zipline.quickjs.JS_GetArrayBuffer
import app.cash.zipline.quickjs.JS_GetPropertyUint32
import app.cash.zipline.quickjs.JS_GetTypedArrayBuffer
import app.cash.zipline.quickjs.JsUndefined
import app.cash.zipline.quickjs.JS_IsNull
import app.cash.zipline.quickjs.JS_NewArray
import app.cash.zipline.quickjs.JS_NewInt32
import app.cash.zipline.quickjs.JS_NewArrayBufferCopy
import app.cash.zipline.quickjs.JS_NewTypedArray
import app.cash.zipline.quickjs.JS_SetPropertyUint32
import app.cash.zipline.quickjs.JS_GetContextOpaque
import app.cash.zipline.quickjs.JS_GetPropertyStr
import app.cash.zipline.quickjs.JS_GetRuntime
import app.cash.zipline.quickjs.JS_HasProperty
import app.cash.zipline.quickjs.JS_IsArray
import app.cash.zipline.quickjs.JS_IsException
import app.cash.zipline.quickjs.JS_IsRegisteredClass
import app.cash.zipline.quickjs.JS_IsUndefined
import app.cash.zipline.quickjs.JS_NewAtom
import app.cash.zipline.quickjs.JS_NewClass
import app.cash.zipline.quickjs.JS_NewClassID
import app.cash.zipline.quickjs.JS_NewContextNoEval
import app.cash.zipline.quickjs.JS_NewObjectClass
import app.cash.zipline.quickjs.JS_NewRuntime
import app.cash.zipline.quickjs.JS_NewString
import app.cash.zipline.quickjs.JS_READ_OBJ_BYTECODE
import app.cash.zipline.quickjs.JS_READ_OBJ_REFERENCE
import app.cash.zipline.quickjs.JS_ReadObject
import app.cash.zipline.quickjs.JS_ResolveModule
import app.cash.zipline.quickjs.JS_RunGC
import app.cash.zipline.quickjs.JS_SetContextOpaque
import app.cash.zipline.quickjs.JS_SetGCThreshold
import app.cash.zipline.quickjs.JS_SetInterruptHandler
import app.cash.zipline.quickjs.JS_SetMaxStackSize
import app.cash.zipline.quickjs.JS_SetMemoryLimit
import app.cash.zipline.quickjs.JS_SetProperty
import app.cash.zipline.quickjs.JS_SetPropertyFunctionList
import app.cash.zipline.quickjs.JS_TAG_BOOL
import app.cash.zipline.quickjs.JS_TAG_EXCEPTION
import app.cash.zipline.quickjs.JS_TAG_FLOAT64
import app.cash.zipline.quickjs.JS_TAG_INT
import app.cash.zipline.quickjs.JS_TAG_NULL
import app.cash.zipline.quickjs.JS_TAG_OBJECT
import app.cash.zipline.quickjs.JS_TAG_STRING
import app.cash.zipline.quickjs.JS_TAG_UNDEFINED
import app.cash.zipline.quickjs.JS_ToCString
import app.cash.zipline.quickjs.JS_WRITE_OBJ_BYTECODE
import app.cash.zipline.quickjs.JS_WRITE_OBJ_REFERENCE
import app.cash.zipline.quickjs.JS_WriteObject
import app.cash.zipline.quickjs.JsCallFunction
import app.cash.zipline.quickjs.JsDisconnectFunction
import app.cash.zipline.quickjs.JsFalse
import app.cash.zipline.quickjs.JsTrue
import app.cash.zipline.quickjs.JsValueArrayToInstanceRef
import app.cash.zipline.quickjs.JsValueGetBool
import app.cash.zipline.quickjs.JsValueGetFloat64
import app.cash.zipline.quickjs.JsValueGetInt
import app.cash.zipline.quickjs.JsValueGetNormTag
import app.cash.zipline.quickjs.detachFinalizationRegistry
import app.cash.zipline.quickjs.installFinalizationRegistry
import app.cash.zipline.quickjs.js_free
import kotlin.experimental.ExperimentalNativeApi
import kotlinx.cinterop.CArrayPointer
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.CValue
import kotlinx.cinterop.CValuesRef
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.posix.memcpy
import platform.posix.size_tVar
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.cstr
import kotlinx.cinterop.free
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.refTo
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKStringFromUtf8
import kotlinx.cinterop.utf8
import kotlinx.cinterop.value

@EngineApi
actual class QuickJs private constructor(
  private val sharedRuntime: NativeSharedRuntime,
  internal val context: CPointer<JSContext>,
  initialMemoryLimit: Long = -1L,
  initialGcThreshold: Long = -1L,
  initialMaxStackSize: Long = -1L,
) : AutoCloseable {
  private val runtime: CPointer<JSRuntime>
    get() = sharedRuntime.runtime

  actual companion object {
    actual fun create(): QuickJs {
      val runtime = JS_NewRuntime() ?: throw OutOfMemoryError()
      val context = JS_NewContextNoEval(runtime)
      if (context == null) {
        JS_FreeRuntime(runtime)
        throw OutOfMemoryError()
      }
      return QuickJs(NativeSharedRuntime(runtime), context)
        .apply {
          // Explicitly assign default values to these properties so the backing fields values
          // are consistent with their native fields. (QuickJS doesn't offer accessors for these.)
          memoryLimit = -1L
          gcThreshold = 256L * 1024L
          maxStackSize = 512L * 1024L // Override the QuickJS default which is 256 KiB
        }
    }

    actual fun createSharedRuntime(): QuickJsRuntime = QuickJsRuntime.create()

    internal fun fromSharedRuntime(
      sharedRuntime: NativeSharedRuntime,
      context: CPointer<JSContext>,
      initialMemoryLimit: Long,
      initialGcThreshold: Long,
      initialMaxStackSize: Long,
    ): QuickJs {
      return QuickJs(
        sharedRuntime = sharedRuntime,
        context = context,
        initialMemoryLimit = initialMemoryLimit,
        initialGcThreshold = initialGcThreshold,
        initialMaxStackSize = initialMaxStackSize,
      )
    }

    actual val version: String
      get() = quickJsVersion
  }

  private val jsInterruptHandlerCFunction = staticCFunction(::jsInterruptHandlerGlobal)
  private val thisPtr = StableRef.create(this)
  init {
    JS_SetContextOpaque(context, thisPtr.asCPointer())
    JS_AddGlobalThisGc(context)
    installFinalizationRegistry(context, context)
  }

  private var closed = false
  private var outboundChannel: CallChannel? = null
  private var functionList: CArrayPointer<JSCFunctionListEntry>? = null

  internal fun jsInterruptHandler(runtime: CPointer<JSRuntime>?): Int {
    val interruptHandler = interruptHandler ?: return 0

    JS_SetInterruptHandler(runtime, null, null) // Suppress re-enter.

    val result = try {
      interruptHandler.poll()
    } catch (t: Throwable) {
      // TODO: propagate the interrupt handler's exceptions through JS.
      true // Halt JS.
    } finally {
      // Restore handler if still set.
      if (this.interruptHandler != null) {
        JS_SetInterruptHandler(runtime, jsInterruptHandlerCFunction, thisPtr.asCPointer())
      }
    }

    return if (result) 1 else 0
  }

  actual var interruptHandler: InterruptHandler? = null
    set(value) {
      checkNotClosed()

      field = value
      if (value != null) {
        sharedRuntime.interruptOwner = this
        JS_SetInterruptHandler(runtime, jsInterruptHandlerCFunction, thisPtr.asCPointer())
      } else if (sharedRuntime.interruptOwner === this) {
        sharedRuntime.interruptOwner = null
        JS_SetInterruptHandler(runtime, null, null)
      }
    }

  /** Memory usage statistics for the JavaScript engine. */
  actual val memoryUsage: MemoryUsage
    get() {
      checkNotClosed()
      return sharedRuntime.memoryUsage()
    }

  actual fun computeMemoryUsage(): MemoryUsage = memoryUsage

  /** Default is -1. Use -1 for no limit. */
  actual var memoryLimit: Long = initialMemoryLimit
    set(value) {
      checkNotClosed()

      field = value
      JS_SetMemoryLimit(runtime, value.convert())
    }

  /** Default is 256 KiB. Use -1 to disable automatic GC. */
  actual var gcThreshold: Long = initialGcThreshold
    set(value) {
      checkNotClosed()

      field = value
      JS_SetGCThreshold(runtime, value.convert())
    }

  /** Default is 512 KiB. Use 0 to disable the maximum stack size check. */
  actual var maxStackSize: Long = initialMaxStackSize
    set(value) {
      checkNotClosed()

      field = value
      JS_SetMaxStackSize(runtime, value.convert())
    }

  actual fun evaluate(script: String, fileName: String): Any? {
    checkNotClosed()

    val sourceCodeUtf8 = script.utf8
    val value = JS_Eval(
      context,
      sourceCodeUtf8,
      // Drop trailing '\0':
      (sourceCodeUtf8.size - 1).convert(),
      fileName.utf8,
      JS_EVAL_FLAG_STRICT,
    )
    if (JS_IsException(value) != 0) {
      JS_FreeValue(context, value)
      throwJsException()
    }
    val result = value.toKotlinInstanceOrNull()
    JS_FreeValue(context, value)
    return result
  }

  actual fun compile(sourceCode: String, fileName: String): ByteArray {
    checkNotClosed()

    val sourceCodeUtf8 = sourceCode.utf8
    val compiled = JS_Eval(
      context,
      sourceCodeUtf8,
      // Drop trailing '\0':
      (sourceCodeUtf8.size - 1).convert(),
      fileName.utf8,
      JS_EVAL_FLAG_COMPILE_ONLY or JS_EVAL_FLAG_STRICT,
    )
    if (JS_IsException(compiled) != 0) {
      throwJsException()
    }
    val result = memScoped {
      val bufferLengthVar = alloc<size_tVar>()
      val buffer = JS_WriteObject(
        context,
        bufferLengthVar.ptr,
        compiled,
        JS_WRITE_OBJ_BYTECODE or JS_WRITE_OBJ_REFERENCE,
      )
      val bufferLength = bufferLengthVar.value.toInt()

      val result = if (buffer != null && bufferLength > 0) {
        buffer.readBytes(bufferLength)
      } else {
        null
      }

      JS_FreeValue(context, compiled)
      js_free(context, buffer)

      result
    }
    return result ?: throwJsException()
  }

  actual fun execute(bytecode: ByteArray): Any? {
    checkNotClosed()

    @Suppress("UNCHECKED_CAST") // ByteVar and UByteVar have the same bit layout.
    val bytecodeRef = bytecode.refTo(0) as CValuesRef<UByteVar>
    val obj = JS_ReadObject(
      context,
      bytecodeRef,
      bytecode.size.convert(),
      JS_READ_OBJ_BYTECODE or JS_READ_OBJ_REFERENCE or JS_EVAL_FLAG_STRICT,
    )
    if (JS_IsException(obj) != 0) {
      throwJsException()
    }
    if (JS_ResolveModule(context, obj) != 0) {
      throw QuickJsException("Failed to resolve JS module")
    }
    val value = JS_EvalFunction(context, obj)
    if (JS_IsException(value) != 0) {
      JS_FreeValue(context, value)
      throwJsException()
    }
    val result = value.toKotlinInstanceOrNull()
    JS_FreeValue(context, value)
    return result
  }

  internal actual fun initOutboundChannel(outboundChannel: CallChannel) {
    checkNotClosed()

    val globalThis = JS_GetGlobalObject(context)
    val propertyName = JS_NewAtom(context, OUTBOUND_CHANNEL_NAME)
    try {
      if (JS_HasProperty(context, globalThis, propertyName) != 0) {
        throw IllegalStateException("A global object called $OUTBOUND_CHANNEL_NAME already exists")
      }

      val outboundCallChannelClassId = memScoped {
        if (nativeOutboundCallChannelClassId == 0u) {
          val id = alloc<JSClassIDVar>()
          JS_NewClassID(id.ptr)
          nativeOutboundCallChannelClassId = id.value
        }
        if (JS_IsRegisteredClass(runtime, nativeOutboundCallChannelClassId) == 0) {
          val classDef = alloc<JSClassDef>()
          classDef.class_name = "OutboundCallChannel".cstr.ptr
          JS_NewClass(runtime, nativeOutboundCallChannelClassId, classDef.ptr)
        }
        nativeOutboundCallChannelClassId.toInt()
      }

      val jsOutboundCallChannel = JS_NewObjectClass(context, outboundCallChannelClassId)
      if (JS_IsException(jsOutboundCallChannel) != 0 ||
          JS_SetProperty(context, globalThis, propertyName, jsOutboundCallChannel) <= 0
      ) {
        throwJsException()
      }

      functionList = nativeHeap.allocArrayOf(
        JsCallFunction(staticCFunction(::outboundCall)),
        JsDisconnectFunction(staticCFunction(::outboundDisconnect)),
        JsTakeResultBuffersFunction(staticCFunction(::outboundTakeResultBuffers)),
      )
      JS_SetPropertyFunctionList(context, jsOutboundCallChannel, functionList, 3)
    } finally {
      JS_FreeAtom(context, propertyName)
      JS_FreeValue(context, globalThis)
    }

    this.outboundChannel = outboundChannel
  }

  internal fun jsOutboundCall(argc: Int, argv: CArrayPointer<JSValue>): CValue<JSValue> {
    // argc is what the caller passed, not the declared arity: QuickJS pads argv with undefined up
    // to the declared length, so a guest calling call(json) alone is legal and means "no buffers".
    assert(argc >= 1)
    val arg0 = JsValueArrayToInstanceRef(argv, 0).toKotlinInstanceOrNull() as String
    val arg1 = JsValueArrayToInstanceRef(argv, 1).toKotlinByteArrayArray()
    val result = outboundChannel!!.call(arg0, arg1)
    return JS_NewString(context, result.utf8)
  }

  internal fun jsOutboundTakeResultBuffers(): CValue<JSValue> {
    return outboundChannel!!.takeResultBuffers().toJsInt8ArrayArray()
  }

  internal fun jsOutboundDisconnect(argc: Int, argv: CArrayPointer<JSValue>): CValue<JSValue> {
    assert(argc == 1)
    val arg0 = JsValueArrayToInstanceRef(argv, 0).toKotlinInstanceOrNull() as String
    val result = outboundChannel!!.disconnect(arg0)
    return result.toJsValue()
  }

  internal actual fun getInboundChannel(): CallChannel {
    checkNotClosed()

    val globalThis = JS_GetGlobalObject(context)
    val inboundChannelAtom = JS_NewAtom(context, INBOUND_CHANNEL_NAME)
    val hasProperty = JS_HasProperty(context, globalThis, inboundChannelAtom) != 0
    JS_FreeValue(context, globalThis)
    JS_FreeAtom(context, inboundChannelAtom)
    check(hasProperty) { "A global JavaScript object called $INBOUND_CHANNEL_NAME was not found. Try confirming that Zipline.get() has been called." }

    return InboundCallChannel(this)
  }

  actual fun gc() {
    JS_RunGC(runtime)
  }

  actual fun executePendingJobs(): Int {
    var executed = 0
    while (true) {
      memScoped {
        val pctx = alloc<CPointerVar<JSContext>>()
        val ret = JS_ExecutePendingJob(runtime, pctx.ptr)
        when {
          ret < 0 -> {
            // Error occurred
            val ctx = pctx.value
            if (ctx != null) {
              val exception = JS_GetException(ctx)
              val jsException = toKotlinException(exception)
              JS_FreeValue(ctx, exception)
              throw jsException
            }
            return -1
          }
          ret == 0 -> {
            // No more jobs
            return executed
          }
          else -> {
            executed++
          }
        }
      }
    }
  }

  actual override fun close() {
    if (!closed) {
      if (sharedRuntime.interruptOwner === this) {
        sharedRuntime.interruptOwner = null
        JS_SetInterruptHandler(runtime, null, null)
      }
      functionList?.let { ptr ->
        nativeHeap.free(ptr)
      }
      functionList = null
      detachFinalizationRegistry(context)
      JS_SetContextOpaque(context, null)
      JS_FreeContext(context)
      sharedRuntime.release()
      thisPtr.dispose()
      closed = true
    }
  }

  internal fun checkNotClosed() {
    check(!closed) { "QuickJs instance was closed" }
  }

  private fun toKotlinException(exceptionValue: CValue<JSValue>): QuickJsException {
    val messageValue = JS_GetPropertyStr(context, exceptionValue, "message")
    val stackValue = JS_GetPropertyStr(context, exceptionValue, "stack")

    val message = JS_ToCString(
      context,
      messageValue.takeUnless { JS_IsUndefined(messageValue) != 0 } ?: exceptionValue,
    )?.toKStringFromUtf8() ?: ""
    JS_FreeValue(context, messageValue)

    val stack = JS_ToCString(context, stackValue)!!.toKStringFromUtf8()
    JS_FreeValue(context, stackValue)

    return QuickJsException(message, stack)
  }

  private fun throwJsException(): Nothing {
    val exceptionValue = JS_GetException(context)

    val messageValue = JS_GetPropertyStr(context, exceptionValue, "message")
    val stackValue = JS_GetPropertyStr(context, exceptionValue, "stack")

    val message = JS_ToCString(
      context,
      messageValue.takeUnless { JS_IsUndefined(messageValue) != 0 } ?: exceptionValue,
    )?.toKStringFromUtf8() ?: ""
    JS_FreeValue(context, messageValue)

    val stack = JS_ToCString(context, stackValue)!!.toKStringFromUtf8()
    JS_FreeValue(context, stackValue)
    JS_FreeValue(context, exceptionValue)

    throw QuickJsException(message, stack)
  }

  /**
   * Copies [this] into the engine as a JavaScript array of `Int8Array`, one `memcpy` per element.
   *
   * `JS_NewArrayBufferCopy` allocates and copies in C, so the engine owns what it collects and the
   * Kotlin array can be freed the moment this returns. That single copy is the whole point: as
   * text the same bytes cost a transcode, a 1.33-3.57x inflation, and a parse.
   */
  internal fun Array<ByteArray>.toJsInt8ArrayArray(): CValue<JSValue> {
    val result = JS_NewArray(context)
    for ((index, bytes) in withIndex()) {
      val buffer = when {
        bytes.isEmpty() -> JS_NewArrayBufferCopy(context, null, 0u)
        else -> bytes.usePinned { pinned ->
          JS_NewArrayBufferCopy(
            context,
            pinned.addressOf(0).reinterpret(),
            bytes.size.convert(),
          )
        }
      }
      // Three arguments, not one: given an ArrayBuffer, QuickJS's typed-array constructor reads
      // argv[1] as the byte offset and argv[2] as the length regardless of argc, so a shorter call
      // reads uninitialised memory and yields a zero-length array.
      val int8Array = memScoped {
        val args = allocArrayOf(buffer, JS_NewInt32(context, 0), JsUndefined())
        JS_NewTypedArray(context, 3, args, JS_TYPED_ARRAY_INT8)
      }
      JS_FreeValue(context, buffer)
      JS_SetPropertyUint32(context, result, index.toUInt(), int8Array)
    }
    return result
  }

  /**
   * Copies a JavaScript array of typed arrays back out, honouring each view's offset and length.
   *
   * A view into a larger buffer is normal - Kotlin/JS `ByteArray` is an `Int8Array` - so reading
   * `.buffer` alone would hand back the wrong bytes. A detached buffer reports no data at all and
   * is an error rather than a crash.
   */
  internal fun CValue<JSValue>.toKotlinByteArrayArray(): Array<ByteArray> {
    // A caller that passes no buffers at all is normal - QuickJS pads a short argument list with
    // undefined up to the declared arity - and means an empty list, not an error. The JNI side
    // tolerates the same thing.
    if (JS_IsUndefined(this) != 0 || JS_IsNull(this) != 0) return emptyArray()

    val lengthValue = JS_GetPropertyStr(context, this, "length")
    val length = lengthValue.toKotlinInstanceOrNull() as? Int ?: 0
    JS_FreeValue(context, lengthValue)
    if (length == 0) return emptyArray()

    return Array(length) { index ->
      val element = JS_GetPropertyUint32(context, this, index.toUInt())
      try {
        element.toKotlinByteArray()
      } finally {
        JS_FreeValue(context, element)
      }
    }
  }

  private fun CValue<JSValue>.toKotlinByteArray(): ByteArray = memScoped {
    val byteOffset = alloc<size_tVar>()
    val byteLength = alloc<size_tVar>()
    val bytesPerElement = alloc<size_tVar>()
    val buffer = JS_GetTypedArrayBuffer(
      context,
      this@toKotlinByteArray,
      byteOffset.ptr,
      byteLength.ptr,
      bytesPerElement.ptr,
    )
    try {
      val size = alloc<size_tVar>()
      val data = JS_GetArrayBuffer(context, size.ptr, buffer)
        ?: throw IllegalStateException("the guest handed back a detached ArrayBuffer")
      val length = byteLength.value.toInt()
      if (length == 0) return@memScoped ByteArray(0)
      val result = ByteArray(length)
      result.usePinned { pinned ->
        memcpy(
          pinned.addressOf(0),
          data + byteOffset.value.toLong(),
          length.convert(),
        )
      }
      result
    } finally {
      JS_FreeValue(context, buffer)
    }
  }

  internal fun CValue<JSValue>.toKotlinInstanceOrNull(): Any? {
    return when (JsValueGetNormTag(this)) {
      JS_TAG_EXCEPTION -> throwJsException()
      JS_TAG_STRING -> {
        val cString = JS_ToCString(context, this)!!
        val string = cString.toKStringFromUtf8()
        JS_FreeCString(context, cString)
        string
      }

      JS_TAG_BOOL -> JsValueGetBool(this) != 0
      JS_TAG_INT -> JsValueGetInt(this)
      JS_TAG_FLOAT64 -> JsValueGetFloat64(this)
      JS_TAG_NULL, JS_TAG_UNDEFINED -> null
      JS_TAG_OBJECT -> {
        if (JS_IsArray(context, this) != 0) {
          val lengthProperty = JS_GetPropertyStr(context, this, "length")
          val length = JsValueGetInt(lengthProperty)
          JS_FreeValue(context, lengthProperty)

          Array(length) {
            val element = JS_GetPropertyUint32(context, this, it.convert())
            val value = element.toKotlinInstanceOrNull()
            JS_FreeValue(context, element)
            value
          }
        } else {
          null
        }
      }
      else -> null
    }
  }

  private fun Boolean.toJsValue(): CValue<JSValue> {
    return if (this) JsTrue() else JsFalse()
  }
}

private var nativeOutboundCallChannelClassId: UInt = 0u

internal fun jsInterruptHandlerGlobal(runtime: CPointer<JSRuntime>?, opaque: COpaquePointer?): Int {
  val quickJs = opaque!!.asStableRef<QuickJs>().get()
  return quickJs.jsInterruptHandler(runtime)
}

@Suppress("UNUSED_PARAMETER") // API shape mandated by QuickJs.
internal fun outboundCall(
  context: CPointer<JSContext>,
  thisVal: CValue<JSValue>,
  argc: Int,
  argv: CArrayPointer<JSValue>,
): CValue<JSValue> {
  val quickJs = JS_GetContextOpaque(context)!!.asStableRef<QuickJs>().get()
  return try {
    quickJs.jsOutboundCall(argc, argv)
  } catch (t: Throwable) {
    t.printStackTrace() // TODO throw to JS return null
    throw t
  }
}

@Suppress("UNUSED_PARAMETER") // API shape mandated by QuickJs.
internal fun outboundTakeResultBuffers(
  context: CPointer<JSContext>,
  thisVal: CValue<JSValue>,
  argc: Int,
  argv: CArrayPointer<JSValue>,
): CValue<JSValue> {
  val quickJs = JS_GetContextOpaque(context)!!.asStableRef<QuickJs>().get()
  return try {
    quickJs.jsOutboundTakeResultBuffers()
  } catch (t: Throwable) {
    t.printStackTrace() // TODO throw to JS return null
    throw t
  }
}

@Suppress("UNUSED_PARAMETER") // API shape mandated by QuickJs.
internal fun outboundDisconnect(
  context: CPointer<JSContext>,
  thisVal: CValue<JSValue>,
  argc: Int,
  argv: CArrayPointer<JSValue>,
): CValue<JSValue> {
  val quickJs = JS_GetContextOpaque(context)!!.asStableRef<QuickJs>().get()
  return try {
    quickJs.jsOutboundDisconnect(argc, argv)
  } catch (t: Throwable) {
    t.printStackTrace() // TODO throw to JS return null
    throw t
  }
}
