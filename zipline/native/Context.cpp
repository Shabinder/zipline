/*
 * Copyright (C) 2019 Square, Inc.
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
#include "Context.h"
#include <algorithm>
#include <cstring>
#include <memory>
#include <assert.h>
#include "OutboundCallChannel.h"
#include "InboundCallChannel.h"
#include "ExceptionThrowers.h"
#include "common/context-no-eval.h"
#include "common/finalization-registry.h"
#include "common/global-gc.h"
#include "jni_string_util.h"
#include "quickjs/quickjs.h"

namespace {

int jsInterruptHandlerPoll(JSRuntime* jsRuntime, void* opaque) {
  (void)jsRuntime;
  auto runtime = reinterpret_cast<SharedRuntime*>(opaque);
  return runtime->pollInterruptHandler();
}

void jsFinalizeOutboundCallChannel(JSRuntime* jsRuntime, JSValue val) {
  (void)jsRuntime;
  auto channel = reinterpret_cast<OutboundCallChannel*>(
      JS_GetOpaque(val, OutboundCallChannel::classId()));
  if (channel) {
    JS_SetOpaque(val, nullptr);
    delete channel;
  }
}

struct JniThreadDetacher {
  JavaVM& javaVm;

  explicit JniThreadDetacher(JavaVM* javaVm) : javaVm(*javaVm) {}

  ~JniThreadDetacher() {
    javaVm.DetachCurrentThread();
  }
};

/**
 * Helper to expose a Java string as standard UTF-8/WTF-8 (NUL-terminated) using the
 * ASCII stack-buffer fast path when possible, falling back to SIMD UTF-16 -> UTF-8 conversion.
 */
struct ScopedUtf8String {
  static constexpr jsize kStackLimit = 4096;

  JNIEnv* env;
  jstring jstr;
  char stackBuf[kStackLimit + 1];
  const char* data;
  size_t length;
  enum class Kind { Empty, Stack, JniChars, HeapUtf8 } kind;
  JniUtf8String heapUtf8;

  ScopedUtf8String(JNIEnv* env, jstring jstr)
      : env(env), jstr(jstr), data(""), length(0), kind(Kind::Empty), heapUtf8{nullptr, 0} {
    if (jstr == nullptr) {
      return;
    }
    const jsize utf16Length = env->GetStringLength(jstr);
    if (utf16Length == 0) {
      return;
    }
    const jsize mutf8Length = env->GetStringUTFLength(jstr);
    if (mutf8Length == utf16Length) {
      // Every UTF-16 code unit is in 0x0001..0x007F (Modified UTF-8 === Standard UTF-8).
      if (utf16Length <= kStackLimit) {
        env->GetStringUTFRegion(jstr, 0, utf16Length, stackBuf);
        stackBuf[utf16Length] = '\0';
        data = stackBuf;
        length = static_cast<size_t>(utf16Length);
        kind = Kind::Stack;
      } else {
        const char* chars = env->GetStringUTFChars(jstr, nullptr);
        if (chars != nullptr) {
          data = chars;
          length = static_cast<size_t>(utf16Length);
          kind = Kind::JniChars;
        } else {
          data = nullptr;
        }
      }
      return;
    }
    if (jni_string_to_utf8(env, jstr, &heapUtf8)) {
      data = heapUtf8.data;
      length = heapUtf8.length;
      kind = Kind::HeapUtf8;
    } else {
      data = nullptr;
    }
  }

  ~ScopedUtf8String() {
    if (kind == Kind::JniChars && data != nullptr) {
      env->ReleaseStringUTFChars(jstr, data);
    } else if (kind == Kind::HeapUtf8) {
      jni_utf8_string_release(&heapUtf8);
    }
  }

  bool ok() const { return data != nullptr; }
};

} // anonymous namespace

// --- SharedRuntime ---

SharedRuntime::SharedRuntime(JNIEnv* env)
    : javaVm(nullptr),
      jniVersion(env->GetVersion()),
      jsRuntime(JS_NewRuntime()),
      refCount(1),
      booleanClass(static_cast<jclass>(env->NewGlobalRef(env->FindClass("java/lang/Boolean")))),
      integerClass(static_cast<jclass>(env->NewGlobalRef(env->FindClass("java/lang/Integer")))),
      doubleClass(static_cast<jclass>(env->NewGlobalRef(env->FindClass("java/lang/Double")))),
      objectClass(static_cast<jclass>(env->NewGlobalRef(env->FindClass("java/lang/Object")))),
      byteArrayClass(static_cast<jclass>(env->NewGlobalRef(env->FindClass("[B")))),
      memoryUsageClass(nullptr),
      quickJsExceptionClass(static_cast<jclass>(env->NewGlobalRef(
          env->FindClass("app/cash/zipline/QuickJsException")))),
      interruptHandlerClass(static_cast<jclass>(env->NewGlobalRef(
          env->FindClass("app/cash/zipline/InterruptHandler")))),
      booleanValueOf(env->GetStaticMethodID(booleanClass, "valueOf", "(Z)Ljava/lang/Boolean;")),
      integerValueOf(env->GetStaticMethodID(integerClass, "valueOf", "(I)Ljava/lang/Integer;")),
      doubleValueOf(env->GetStaticMethodID(doubleClass, "valueOf", "(D)Ljava/lang/Double;")),
      memoryUsageConstructor(nullptr),
      quickJsExceptionConstructor(env->GetMethodID(quickJsExceptionClass, "<init>",
                                                   "(Ljava/lang/String;Ljava/lang/String;)V")),
      quickJsExceptionAddStack(env->GetStaticMethodID(quickJsExceptionClass, "addJavaScriptStack",
                                                      "(Ljava/lang/Throwable;Ljava/lang/String;)V")),
      interruptHandlerPoll(env->GetMethodID(interruptHandlerClass, "poll", "()Z")),
      interruptOwner(nullptr),
      interruptHandler(nullptr) {
  env->GetJavaVM(&javaVm);
  // Look up MemoryUsage lazily-safe: if R8 stripped MemoryUsage (never invoked), clear the error.
  jclass localMemoryUsageClass = env->FindClass("app/cash/zipline/MemoryUsage");
  if (localMemoryUsageClass != nullptr) {
    memoryUsageClass = static_cast<jclass>(env->NewGlobalRef(localMemoryUsageClass));
    memoryUsageConstructor = env->GetMethodID(
        memoryUsageClass, "<init>", "(JJJJJJJJJJJJJJJJJJJJJJJJJJ)V");
    env->DeleteLocalRef(localMemoryUsageClass);
  }
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    if (memoryUsageClass != nullptr) {
      env->DeleteGlobalRef(memoryUsageClass);
      memoryUsageClass = nullptr;
    }
    memoryUsageConstructor = nullptr;
  }
}

SharedRuntime::~SharedRuntime() {
  auto env = getEnv();
  if (jsRuntime != nullptr) {
    JS_SetInterruptHandler(jsRuntime, nullptr, nullptr);
    // Free JSRuntime BEFORE deleting cached JNI global refs, because JS object finalizers
    // (such as OutboundCallChannel) may still use getEnv() during JS_FreeRuntime.
    JS_FreeRuntime(jsRuntime);
    jsRuntime = nullptr;
  }
  if (interruptHandler != nullptr) {
    env->DeleteGlobalRef(interruptHandler);
    interruptHandler = nullptr;
  }
  if (memoryUsageClass != nullptr) {
    env->DeleteGlobalRef(memoryUsageClass);
  }
  env->DeleteGlobalRef(interruptHandlerClass);
  env->DeleteGlobalRef(quickJsExceptionClass);
  env->DeleteGlobalRef(byteArrayClass);
  env->DeleteGlobalRef(objectClass);
  env->DeleteGlobalRef(doubleClass);
  env->DeleteGlobalRef(integerClass);
  env->DeleteGlobalRef(booleanClass);
}

void SharedRuntime::retain() {
  refCount.fetch_add(1, std::memory_order_relaxed);
}

void SharedRuntime::release() {
  if (refCount.fetch_sub(1, std::memory_order_acq_rel) == 1) {
    delete this;
  }
}

JNIEnv* SharedRuntime::getEnv() const {
  JNIEnv* env = nullptr;
  javaVm->GetEnv(reinterpret_cast<void**>(&env), jniVersion);
  if (env) {
    return env;
  }

  javaVm->AttachCurrentThread(
#ifdef __ANDROID__
      &env,
#else
      reinterpret_cast<void**>(&env),
#endif
      nullptr);
  if (env) {
    thread_local JniThreadDetacher detacher(javaVm);
  }
  return env;
}

jobject SharedRuntime::memoryUsage(JNIEnv* env) {
  if (!memoryUsageClass || !memoryUsageConstructor) {
    return nullptr;
  }

  JSMemoryUsage jsMemoryUsage;
  JS_ComputeMemoryUsage(jsRuntime, &jsMemoryUsage);

  return env->NewObject(
      memoryUsageClass,
      memoryUsageConstructor,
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
      jsMemoryUsage.binary_object_size
  );
}

void SharedRuntime::setMemoryLimit(jlong limit) {
  JS_SetMemoryLimit(jsRuntime, limit);
}

void SharedRuntime::setGcThreshold(jlong gcThreshold) {
  JS_SetGCThreshold(jsRuntime, gcThreshold);
}

void SharedRuntime::setMaxStackSize(jlong stackSize) {
  JS_SetMaxStackSize(jsRuntime, stackSize);
}

void SharedRuntime::gc() {
  JS_RunGC(jsRuntime);
}

jint SharedRuntime::executePendingJobs(JNIEnv* env) {
  JSContext* ctx = nullptr;
  int executed = 0;
  while (true) {
    int ret = JS_ExecutePendingJob(jsRuntime, &ctx);
    if (ret < 0) {
      if (ctx) {
        throwJsException(env, ctx);
      }
      return -1;
    }
    if (ret == 0) {
      break;
    }
    executed++;
  }
  return executed;
}

void SharedRuntime::setInterruptHandler(JNIEnv* env, Context* owner, jobject newInterruptHandler) {
  if (interruptHandler != nullptr) {
    env->DeleteGlobalRef(interruptHandler);
    interruptHandler = nullptr;
  }
  if (newInterruptHandler != nullptr) {
    interruptHandler = env->NewGlobalRef(newInterruptHandler);
    interruptOwner = owner;
    JS_SetInterruptHandler(jsRuntime, &jsInterruptHandlerPoll, this);
  } else {
    interruptOwner = nullptr;
    JS_SetInterruptHandler(jsRuntime, nullptr, nullptr);
  }
}

void SharedRuntime::clearInterruptHandlerIfOwner(JNIEnv* env, Context* owner) {
  if (interruptOwner == owner) {
    setInterruptHandler(env, nullptr, nullptr);
  }
}

int SharedRuntime::pollInterruptHandler() {
  jobject handler = interruptHandler;
  if (handler == nullptr) return 0;

  JS_SetInterruptHandler(jsRuntime, nullptr, nullptr); // Suppress re-enter.
  auto env = getEnv();
  const jboolean halt = env->CallBooleanMethod(handler, interruptHandlerPoll);
  if (interruptHandler != nullptr) {
    JS_SetInterruptHandler(jsRuntime, &jsInterruptHandlerPoll, this); // Restore handler.
  }
  return halt;
}

jstring SharedRuntime::toJavaString(JNIEnv* env, JSContext* jsContext, const JSValueConst& value) const {
  size_t utf8Length = 0;
  const char* string = JS_ToCStringLen(jsContext, &utf8Length, value);
  if (string == nullptr) {
    return nullptr;
  }
  jstring result = jni_string_from_utf8_nul_terminated(env, string, utf8Length);
  JS_FreeCString(jsContext, string);
  return result;
}

void SharedRuntime::throwJsException(JNIEnv* env, JSContext* jsContext) const {
  JSValue exceptionValue = JS_GetException(jsContext);

  JSValue messageValue = JS_GetPropertyStr(jsContext, exceptionValue, "message");
  JSValue stackValue = JS_GetPropertyStr(jsContext, exceptionValue, "stack");

  // If the JS does a `throw 2;`, there won't be a message property.
  jstring message = toJavaString(env, jsContext,
                                 JS_IsUndefined(messageValue) ? exceptionValue : messageValue);
  JS_FreeValue(jsContext, messageValue);

  jstring stack = toJavaString(env, jsContext, stackValue);
  JS_FreeValue(jsContext, stackValue);
  JS_FreeValue(jsContext, exceptionValue);

  jthrowable cause = static_cast<jthrowable>(JS_GetContextOpaque(jsContext));
  JS_SetContextOpaque(jsContext, nullptr);

  jobject exception;
  if (cause) {
    exception = env->NewLocalRef(cause);
    env->DeleteGlobalRef(cause);

    // Add the JavaScript stack to this exception.
    env->CallStaticVoidMethod(quickJsExceptionClass, quickJsExceptionAddStack, exception, stack);
  } else {
    exception = env->NewObject(quickJsExceptionClass,
                               quickJsExceptionConstructor,
                               message,
                               stack);
  }

  env->DeleteLocalRef(stack);
  env->DeleteLocalRef(message);

  env->Throw(static_cast<jthrowable>(exception));
}

// --- Context ---

Context::Context(JNIEnv* env)
    : sharedRuntime(new(std::nothrow) SharedRuntime(env)),
      jsRuntime(sharedRuntime ? sharedRuntime->jsRuntime : nullptr),
      jsContext(nullptr),
      lengthAtom(JS_ATOM_NULL),
      callAtom(JS_ATOM_NULL),
      takeResultBuffersAtom(JS_ATOM_NULL),
      disconnectAtom(JS_ATOM_NULL) {
  initContext(env);
}

Context::Context(JNIEnv* env, SharedRuntime* runtime)
    : sharedRuntime(runtime),
      jsRuntime(runtime ? runtime->jsRuntime : nullptr),
      jsContext(nullptr),
      lengthAtom(JS_ATOM_NULL),
      callAtom(JS_ATOM_NULL),
      takeResultBuffersAtom(JS_ATOM_NULL),
      disconnectAtom(JS_ATOM_NULL) {
  if (sharedRuntime != nullptr) {
    sharedRuntime->retain();
  }
  initContext(env);
}

void Context::initContext(JNIEnv* env) {
  if (!sharedRuntime || !jsRuntime) {
    return;
  }
  jsContext = JS_NewContextNoEval(jsRuntime);
  if (!jsContext) {
    return;
  }
  lengthAtom = JS_NewAtom(jsContext, "length");
  callAtom = JS_NewAtom(jsContext, "call");
  takeResultBuffersAtom = JS_NewAtom(jsContext, "takeResultBuffers");
  disconnectAtom = JS_NewAtom(jsContext, "disconnect");

  JS_AddGlobalThisGc(jsContext);

  if (installFinalizationRegistry(jsContext, jsContext) < 0) {
    throwJavaException(env, "java/lang/IllegalStateException",
                       "Failed to install FinalizationRegistry");
  }
}

Context::~Context() {
  if (sharedRuntime != nullptr) {
    auto env = sharedRuntime->getEnv();
    sharedRuntime->clearInterruptHandlerIfOwner(env, this);
    for (auto outbound : outboundCallChannels) {
      outbound->detachContext();
    }
    outboundCallChannels.clear();
    for (auto callChannel : callChannels) {
      delete callChannel;
    }
    callChannels.clear();
    for (auto refs : globalReferences) {
      env->DeleteGlobalRef(refs.second);
    }
    globalReferences.clear();
    if (jsContext != nullptr) {
      jthrowable pendingCause = static_cast<jthrowable>(JS_GetContextOpaque(jsContext));
      if (pendingCause != nullptr) {
        JS_SetContextOpaque(jsContext, nullptr);
        env->DeleteGlobalRef(pendingCause);
      }
      detachFinalizationRegistry(jsContext);
      JS_FreeAtom(jsContext, lengthAtom);
      JS_FreeAtom(jsContext, callAtom);
      JS_FreeAtom(jsContext, takeResultBuffersAtom);
      JS_FreeAtom(jsContext, disconnectAtom);
      JS_FreeContext(jsContext);
      jsContext = nullptr;
    }
    sharedRuntime->release();
    sharedRuntime = nullptr;
  }
}

void Context::onOutboundCallChannelDestroyed(OutboundCallChannel* channel) {
  auto it = std::find(outboundCallChannels.begin(), outboundCallChannels.end(), channel);
  if (it != outboundCallChannels.end()) {
    outboundCallChannels.erase(it);
  }
}

jobject Context::execute(JNIEnv* env, jbyteArray byteCode) {
  const auto buffer = env->GetByteArrayElements(byteCode, nullptr);
  const auto bufferLength = env->GetArrayLength(byteCode);
  const auto flags = JS_READ_OBJ_BYTECODE | JS_READ_OBJ_REFERENCE | JS_EVAL_FLAG_STRICT;
  auto obj = JS_ReadObject(jsContext, reinterpret_cast<const uint8_t*>(buffer), bufferLength, flags);
  env->ReleaseByteArrayElements(byteCode, buffer, JNI_ABORT);

  if (JS_IsException(obj)) {
    throwJsException(env, obj);
    return nullptr;
  }

  if (JS_ResolveModule(jsContext, obj)) {
    throwJsExceptionFmt(env, this, "Failed to resolve JS module");
    return nullptr;
  }

  auto val = JS_EvalFunction(jsContext, obj);
  jobject result;
  if (!JS_IsException(val)) {
    result = toJavaObject(env, val, false);
  } else {
    result = nullptr;
    throwJsException(env, val);
  }
  JS_FreeValue(jsContext, val);

  return result;
}

jobject Context::evaluate(JNIEnv* env, jstring source, jstring file) {
  ScopedUtf8String sourceUtf8(env, source);
  if (!sourceUtf8.ok()) {
    return nullptr;
  }
  ScopedUtf8String fileUtf8(env, file);
  if (!fileUtf8.ok()) {
    return nullptr;
  }

  auto val = JS_Eval(jsContext, sourceUtf8.data, sourceUtf8.length, fileUtf8.data,
                     JS_EVAL_FLAG_STRICT);
  jobject result;
  if (!JS_IsException(val)) {
    result = toJavaObject(env, val, false);
  } else {
    result = nullptr;
    throwJsException(env, val);
  }
  JS_FreeValue(jsContext, val);
  return result;
}

jbyteArray Context::compile(JNIEnv* env, jstring source, jstring file) {
  ScopedUtf8String sourceUtf8(env, source);
  if (!sourceUtf8.ok()) {
    return nullptr;
  }
  ScopedUtf8String fileUtf8(env, file);
  if (!fileUtf8.ok()) {
    return nullptr;
  }

  auto compiled = JS_Eval(jsContext, sourceUtf8.data, sourceUtf8.length, fileUtf8.data,
                          JS_EVAL_FLAG_COMPILE_ONLY | JS_EVAL_FLAG_STRICT);

  if (JS_IsException(compiled)) {
    throwJsException(env, compiled);
    JS_FreeValue(jsContext, compiled);
    return nullptr;
  }

  size_t bufferLength = 0;
  auto buffer = JS_WriteObject(jsContext, &bufferLength, compiled,
                               JS_WRITE_OBJ_BYTECODE | JS_WRITE_OBJ_REFERENCE);

  auto result = buffer && bufferLength > 0 ? env->NewByteArray(bufferLength) : nullptr;
  if (result) {
    env->SetByteArrayRegion(result, 0, bufferLength, reinterpret_cast<const jbyte*>(buffer));
  } else {
    throwJsException(env, compiled);
  }

  JS_FreeValue(jsContext, compiled);
  js_free(jsContext, buffer);

  return result;
}

void Context::setInterruptHandler(JNIEnv* env, jobject newInterruptHandler) {
  sharedRuntime->setInterruptHandler(env, this, newInterruptHandler);
}

jobject Context::memoryUsage(JNIEnv* env) {
  return sharedRuntime->memoryUsage(env);
}

void Context::setMemoryLimit(JNIEnv* env, jlong limit) {
  (void)env;
  sharedRuntime->setMemoryLimit(limit);
}

void Context::setGcThreshold(JNIEnv* env, jlong gcThreshold) {
  (void)env;
  sharedRuntime->setGcThreshold(gcThreshold);
}

void Context::setMaxStackSize(JNIEnv* env, jlong stackSize) {
  (void)env;
  sharedRuntime->setMaxStackSize(stackSize);
}

void Context::gc(JNIEnv* env) {
  (void)env;
  sharedRuntime->gc();
}

jint Context::executePendingJobs(JNIEnv* env) {
  return sharedRuntime->executePendingJobs(env);
}

InboundCallChannel* Context::getInboundCallChannel(JNIEnv* env, jstring name) {
  JSValue global = JS_GetGlobalObject(jsContext);

  const char* nameStr = env->GetStringUTFChars(name, 0);

  JSValue obj = JS_GetPropertyStr(jsContext, global, nameStr);

  InboundCallChannel* inboundCallChannel = nullptr;
  if (JS_IsObject(obj)) {
    inboundCallChannel = new InboundCallChannel(jsContext, nameStr);
    if (!env->ExceptionCheck()) {
      callChannels.push_back(inboundCallChannel);
    } else {
      delete inboundCallChannel;
      inboundCallChannel = nullptr;
    }
  } else if (JS_IsException(obj)) {
    throwJsException(env, obj);
  } else {
    const char* msg = JS_IsUndefined(obj)
                      ? "A global JavaScript object called %s was not found. Try confirming that Zipline.get() has been called."
                      : "JavaScript global called %s is not an object";
    throwJavaException(env, "java/lang/IllegalStateException", msg, nameStr);
  }

  JS_FreeValue(jsContext, obj);

  env->ReleaseStringUTFChars(name, nameStr);
  JS_FreeValue(jsContext, global);

  return inboundCallChannel;
}

void Context::setOutboundCallChannel(JNIEnv* env, jstring name, jobject callChannel) {
  auto global = JS_GetGlobalObject(jsContext);

  const char* nameStr = env->GetStringUTFChars(name, 0);

  const auto objName = JS_NewAtom(jsContext, nameStr);
  if (!JS_HasProperty(jsContext, global, objName)) {
    JSClassID classId = OutboundCallChannel::classId();
    bool registered = JS_IsRegisteredClass(jsRuntime, classId) != 0;
    if (!registered) {
      JSClassDef classDef;
      memset(&classDef, 0, sizeof(JSClassDef));
      classDef.class_name = "OutboundCallChannel";
      classDef.finalizer = jsFinalizeOutboundCallChannel;
      if (JS_NewClass(jsRuntime, classId, &classDef) < 0) {
        throwJavaException(env, "java/lang/NullPointerException",
                           "Failed to allocate JavaScript OutboundCallChannel class");
      } else {
        registered = true;
      }
    }
    if (registered) {
      auto jsOutboundCallChannel = JS_NewObjectClass(jsContext, classId);
      if (JS_IsException(jsOutboundCallChannel) || JS_SetProperty(jsContext, global, objName, jsOutboundCallChannel) <= 0) {
        throwJsException(env, jsOutboundCallChannel);
      } else {
        std::unique_ptr<OutboundCallChannel> javaObject(
            new OutboundCallChannel(this, env, nameStr, callChannel, jsOutboundCallChannel));
        if (!env->ExceptionCheck()) {
          OutboundCallChannel* raw = javaObject.release();
          outboundCallChannels.push_back(raw);
          JS_SetOpaque(jsOutboundCallChannel, raw);
        }
      }
    }
  } else {
    throwJavaException(env, "java/lang/IllegalArgumentException",
                       "A global object called %s already exists", nameStr);
  }
  JS_FreeAtom(jsContext, objName);
  env->ReleaseStringUTFChars(name, nameStr);
  JS_FreeValue(jsContext, global);
}

jobject
Context::toJavaObject(JNIEnv* env, const JSValueConst& value, bool throwOnUnsupportedType) {
  jobject result;
  switch (JS_VALUE_GET_NORM_TAG(value)) {
    case JS_TAG_EXCEPTION: {
      throwJsException(env, value);
      result = nullptr;
      break;
    }

    case JS_TAG_STRING: {
      result = toJavaString(env, value);
      break;
    }

    case JS_TAG_BOOL: {
      jvalue v;
      v.z = static_cast<jboolean>(JS_VALUE_GET_BOOL(value));
      result = env->CallStaticObjectMethodA(sharedRuntime->booleanClass, sharedRuntime->booleanValueOf, &v);
      break;
    }

    case JS_TAG_INT: {
      jvalue v;
      v.i = static_cast<jint>(JS_VALUE_GET_INT(value));
      result = env->CallStaticObjectMethodA(sharedRuntime->integerClass, sharedRuntime->integerValueOf, &v);
      break;
    }

    case JS_TAG_FLOAT64: {
      jvalue v;
      v.d = static_cast<jdouble>(JS_VALUE_GET_FLOAT64(value));
      result = env->CallStaticObjectMethodA(sharedRuntime->doubleClass, sharedRuntime->doubleValueOf, &v);
      break;
    }

    case JS_TAG_NULL:
    case JS_TAG_UNDEFINED:
      result = nullptr;
      break;

    case JS_TAG_OBJECT:
      if (JS_IsArray(jsContext, value)) {
        auto arrayLengthProperty = JS_GetProperty(jsContext, value, lengthAtom);
        const auto arrayLength = JS_VALUE_GET_INT(arrayLengthProperty);
        JS_FreeValue(jsContext, arrayLengthProperty);

        result = env->NewObjectArray(arrayLength, sharedRuntime->objectClass, nullptr);
        for (int i = 0; i < arrayLength && !env->ExceptionCheck(); i++) {
          auto element = JS_GetPropertyUint32(jsContext, value, i);
          auto javaElement = toJavaObject(env, element);
          if (!env->ExceptionCheck()) {
            env->SetObjectArrayElement(static_cast<jobjectArray>(result), i, javaElement);
          }
          if (javaElement != nullptr) {
            env->DeleteLocalRef(javaElement);
          }
          JS_FreeValue(jsContext, element);
        }
        break;
      }
      // Fall through.
    default:
      if (throwOnUnsupportedType) {
        auto str = JS_ToCString(jsContext, value);
        throwJsExceptionFmt(env, this, "Cannot marshal value %s to Java", str);
        JS_FreeCString(jsContext, str);
      }
      result = nullptr;
      break;
  }
  return result;
}

void Context::throwJsException(JNIEnv* env, const JSValue& value) const {
  (void)value;
  sharedRuntime->throwJsException(env, jsContext);
}

JSValue Context::throwJavaExceptionFromJs(JNIEnv* env) const {
  assert(env->ExceptionCheck()); // There must be something to throw.
  assert(JS_GetContextOpaque(jsContext) == nullptr); // There can't be a pending thrown exception.
  auto exception = env->ExceptionOccurred();
  env->ExceptionClear();
  JS_SetContextOpaque(jsContext, env->NewGlobalRef(exception));
  return JS_ThrowInternalError(jsContext, "Java Exception");
}

JNIEnv* Context::getEnv() const {
  return sharedRuntime->getEnv();
}

std::string Context::toCppString(JNIEnv* env, jstring string) const {
  JniUtf8String utf8 = {nullptr, 0};
  if (!jni_string_to_utf8(env, string, &utf8)) {
    return std::string();
  }
  std::string result(utf8.data, utf8.length);
  jni_utf8_string_release(&utf8);
  return result;
}

JSValue Context::toJsInt8ArrayArray(JNIEnv* env, jobjectArray buffers) const {
  JSValue result = JS_NewArray(jsContext);
  if (buffers == nullptr) {
    return result;
  }

  const jsize count = env->GetArrayLength(buffers);
  for (jsize i = 0; i < count; i++) {
    jbyteArray element = static_cast<jbyteArray>(env->GetObjectArrayElement(buffers, i));
    const jsize length = element != nullptr ? env->GetArrayLength(element) : 0;

    JSValue arrayBuffer;
    if (length > 0) {
      jbyte* bytes = env->GetByteArrayElements(element, nullptr);
      arrayBuffer = JS_NewArrayBufferCopy(jsContext,
                                          reinterpret_cast<const uint8_t*>(bytes),
                                          static_cast<size_t>(length));
      env->ReleaseByteArrayElements(element, bytes, JNI_ABORT);
    } else {
      arrayBuffer = JS_NewArrayBufferCopy(jsContext, nullptr, 0);
    }

    // Three arguments, not one. Given an ArrayBuffer, js_typed_array_constructor reads argv[1] as
    // the byte offset and argv[2] as the length without checking argc, so a shorter call reads
    // whatever is next in memory - which silently produced zero-length arrays.
    JSValue args[3] = { arrayBuffer, JS_NewInt32(jsContext, 0), JS_UNDEFINED };
    JSValue int8Array = JS_NewTypedArray(jsContext, 3, args, JS_TYPED_ARRAY_INT8);
    JS_FreeValue(jsContext, arrayBuffer);
    JS_SetPropertyUint32(jsContext, result, static_cast<uint32_t>(i), int8Array);

    if (element != nullptr) {
      env->DeleteLocalRef(element);
    }
  }
  return result;
}

jobjectArray Context::toJavaByteArrayArray(JNIEnv* env, const JSValueConst& value) const {
  uint32_t count = 0;
  JSValue lengthValue = JS_GetProperty(jsContext, value, lengthAtom);
  if (!JS_IsUndefined(lengthValue)) {
    JS_ToUint32(jsContext, &count, lengthValue);
  }
  JS_FreeValue(jsContext, lengthValue);

  jobjectArray result = env->NewObjectArray(
      static_cast<jsize>(count), sharedRuntime->byteArrayClass, nullptr);

  for (uint32_t i = 0; i < count; i++) {
    JSValue element = JS_GetPropertyUint32(jsContext, value, i);

    size_t byteOffset = 0;
    size_t byteLength = 0;
    size_t bytesPerElement = 0;
    JSValue arrayBuffer = JS_GetTypedArrayBuffer(jsContext, element, &byteOffset, &byteLength,
                                                 &bytesPerElement);
    if (JS_IsException(arrayBuffer)) {
      JS_FreeValue(jsContext, element);
      throwJavaException(env, "java/lang/IllegalStateException",
                         "expected a typed array in the buffer list at index %d", i);
      return nullptr;
    }

    size_t size = 0;
    uint8_t* data = JS_GetArrayBuffer(jsContext, &size, arrayBuffer);
    if (data == nullptr && byteLength > 0) {
      JS_FreeValue(jsContext, arrayBuffer);
      JS_FreeValue(jsContext, element);
      throwJavaException(env, "java/lang/IllegalStateException",
                         "the guest handed back a detached ArrayBuffer at index %d", i);
      return nullptr;
    }

    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(byteLength));
    if (byteLength > 0) {
      env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(byteLength),
                              reinterpret_cast<const jbyte*>(data + byteOffset));
    }
    env->SetObjectArrayElement(result, static_cast<jsize>(i), bytes);
    env->DeleteLocalRef(bytes);

    JS_FreeValue(jsContext, arrayBuffer);
    JS_FreeValue(jsContext, element);
  }

  return result;
}

JSValue Context::toJsString(JNIEnv* env, jstring javaString) const {
  if (javaString == nullptr) {
    return JS_NULL;
  }
  ScopedUtf8String utf8(env, javaString);
  if (!utf8.ok()) {
    return JS_EXCEPTION;
  }
  return JS_NewStringLen(this->jsContext, utf8.data, utf8.length);
}

jstring Context::toJavaString(JNIEnv* env, const JSValueConst& value) const {
  return sharedRuntime->toJavaString(env, jsContext, value);
}
