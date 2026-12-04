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
#include <jni.h>
#include <new>
#include "Context.h"
#include "InboundCallChannel.h"
#include "ExceptionThrowers.h"

// --- QuickJsRuntime JNI ---

extern "C" JNIEXPORT jlong JNICALL
Java_app_cash_zipline_QuickJsRuntime_createRuntime(JNIEnv* env, jclass type) {
  (void)type;
  SharedRuntime* r = new(std::nothrow) SharedRuntime(env);
  if (!r || !r->jsRuntime) {
    delete r;
    r = nullptr;
  }
  return reinterpret_cast<jlong>(r);
}

extern "C" JNIEXPORT void JNICALL
Java_app_cash_zipline_QuickJsRuntime_destroyRuntime(JNIEnv* env, jobject thiz, jlong _runtime) {
  (void)env;
  (void)thiz;
  SharedRuntime* runtime = reinterpret_cast<SharedRuntime*>(_runtime);
  if (runtime) {
    runtime->release();
  }
}

extern "C" JNIEXPORT jlong JNICALL
Java_app_cash_zipline_QuickJsRuntime_createContext(JNIEnv* env, jobject thiz, jlong _runtime) {
  (void)thiz;
  SharedRuntime* runtime = reinterpret_cast<SharedRuntime*>(_runtime);
  if (!runtime) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJsRuntime was closed");
    return 0L;
  }
  Context* c = new(std::nothrow) Context(env, runtime);
  if (!c || !c->jsContext || !c->jsRuntime) {
    delete c;
    c = nullptr;
  }
  return reinterpret_cast<jlong>(c);
}

extern "C" JNIEXPORT jobject JNICALL
Java_app_cash_zipline_QuickJsRuntime_memoryUsage(JNIEnv* env, jobject thiz, jlong _runtime) {
  (void)thiz;
  SharedRuntime* runtime = reinterpret_cast<SharedRuntime*>(_runtime);
  if (!runtime) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJsRuntime was closed");
    return nullptr;
  }
  return runtime->memoryUsage(env);
}

extern "C" JNIEXPORT void JNICALL
Java_app_cash_zipline_QuickJsRuntime_setMemoryLimit(JNIEnv* env, jobject thiz, jlong _runtime, jlong limit) {
  (void)thiz;
  SharedRuntime* runtime = reinterpret_cast<SharedRuntime*>(_runtime);
  if (!runtime) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJsRuntime was closed");
    return;
  }
  runtime->setMemoryLimit(limit);
}

extern "C" JNIEXPORT void JNICALL
Java_app_cash_zipline_QuickJsRuntime_setGcThreshold(JNIEnv* env, jobject thiz, jlong _runtime, jlong gcThreshold) {
  (void)thiz;
  SharedRuntime* runtime = reinterpret_cast<SharedRuntime*>(_runtime);
  if (!runtime) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJsRuntime was closed");
    return;
  }
  runtime->setGcThreshold(gcThreshold);
}

extern "C" JNIEXPORT void JNICALL
Java_app_cash_zipline_QuickJsRuntime_setMaxStackSize(JNIEnv* env, jobject thiz, jlong _runtime, jlong stackSize) {
  (void)thiz;
  SharedRuntime* runtime = reinterpret_cast<SharedRuntime*>(_runtime);
  if (!runtime) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJsRuntime was closed");
    return;
  }
  runtime->setMaxStackSize(stackSize);
}

extern "C" JNIEXPORT void JNICALL
Java_app_cash_zipline_QuickJsRuntime_gc(JNIEnv* env, jobject thiz, jlong _runtime) {
  (void)thiz;
  SharedRuntime* runtime = reinterpret_cast<SharedRuntime*>(_runtime);
  if (!runtime) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJsRuntime was closed");
    return;
  }
  runtime->gc();
}

extern "C" JNIEXPORT jint JNICALL
Java_app_cash_zipline_QuickJsRuntime_executePendingJobs(JNIEnv* env, jobject thiz, jlong _runtime) {
  (void)thiz;
  SharedRuntime* runtime = reinterpret_cast<SharedRuntime*>(_runtime);
  if (!runtime) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJsRuntime was closed");
    return 0;
  }
  return runtime->executePendingJobs(env);
}

// --- QuickJs JNI ---

extern "C" JNIEXPORT jlong JNICALL
Java_app_cash_zipline_QuickJs_createContext(JNIEnv* env, jclass type) {
  (void)type;
  Context* c = new(std::nothrow) Context(env);
  if (!c || !c->jsContext || !c->jsRuntime) {
    delete c;
    c = nullptr;
  }
  return reinterpret_cast<jlong>(c);
}

extern "C" JNIEXPORT void JNICALL
Java_app_cash_zipline_QuickJs_destroyContext(JNIEnv* env, jobject type, jlong context) {
  (void)env;
  (void)type;
  delete reinterpret_cast<Context*>(context);
}

extern "C" JNIEXPORT jlong JNICALL
Java_app_cash_zipline_QuickJs_getInboundCallChannel(JNIEnv* env, jobject thiz, jlong _context, jstring name) {
  (void)thiz;
  Context* context = reinterpret_cast<Context*>(_context);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return 0L;
  }

  return reinterpret_cast<jlong>(context->getInboundCallChannel(env, name));
}

extern "C" JNIEXPORT void JNICALL
Java_app_cash_zipline_QuickJs_setOutboundCallChannel(JNIEnv* env, jobject thiz, jlong _context,
                                             jstring name, jobject callChannel) {
  (void)thiz;
  Context* context = reinterpret_cast<Context*>(_context);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return;
  }
  context->setOutboundCallChannel(env, name, callChannel);
}

extern "C" JNIEXPORT jobject JNICALL
Java_app_cash_zipline_QuickJs_execute__J_3B(JNIEnv* env, jobject thiz, jlong _context, jbyteArray bytecode) {
  (void)thiz;
  Context* context = reinterpret_cast<Context*>(_context);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return nullptr;
  }
  return context->execute(env, bytecode);
}

extern "C" JNIEXPORT jobject JNICALL
Java_app_cash_zipline_QuickJs_execute__JLjava_lang_String_2Ljava_lang_String_2(
    JNIEnv* env, jobject thiz, jlong _context, jstring sourceCode, jstring fileName) {
  (void)thiz;
  Context* context = reinterpret_cast<Context*>(_context);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return nullptr;
  }
  return context->evaluate(env, sourceCode, fileName);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_cash_zipline_QuickJs_compile(JNIEnv* env, jobject thiz, jlong _context, jstring sourceCode, jstring fileName) {
  (void)thiz;
  Context* context = reinterpret_cast<Context*>(_context);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return nullptr;
  }
  return context->compile(env, sourceCode, fileName);
}

extern "C" JNIEXPORT void JNICALL
Java_app_cash_zipline_QuickJs_setInterruptHandler(JNIEnv* env, jobject type, jlong context_, jobject interruptHandler) {
  (void)type;
  Context* context = reinterpret_cast<Context*>(context_);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return;
  }
  context->setInterruptHandler(env, interruptHandler);
}

extern "C" JNIEXPORT jobject JNICALL
Java_app_cash_zipline_QuickJs_memoryUsage(JNIEnv* env, jobject type, jlong context_) {
  (void)type;
  Context* context = reinterpret_cast<Context*>(context_);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return nullptr;
  }
  return context->memoryUsage(env);
}

extern "C" JNIEXPORT void JNICALL
Java_app_cash_zipline_QuickJs_setMemoryLimit(JNIEnv* env, jobject type, jlong context_, jlong limit) {
  (void)type;
  Context* context = reinterpret_cast<Context*>(context_);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return;
  }
  context->setMemoryLimit(env, limit);
}

extern "C" JNIEXPORT void JNICALL
Java_app_cash_zipline_QuickJs_setGcThreshold(JNIEnv* env, jobject type, jlong context_, jlong gcThreshold) {
  (void)type;
  Context* context = reinterpret_cast<Context*>(context_);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return;
  }
  context->setGcThreshold(env, gcThreshold);
}

extern "C" JNIEXPORT void JNICALL
Java_app_cash_zipline_QuickJs_gc(JNIEnv* env, jobject type, jlong context_) {
  (void)type;
  Context* context = reinterpret_cast<Context*>(context_);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return;
  }
  context->gc(env);
}

extern "C" JNIEXPORT jint JNICALL
Java_app_cash_zipline_QuickJs_executePendingJobs(JNIEnv* env, jobject type, jlong context_) {
  (void)type;
  Context* context = reinterpret_cast<Context*>(context_);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return 0;
  }
  return context->executePendingJobs(env);
}

extern "C" JNIEXPORT void JNICALL
Java_app_cash_zipline_QuickJs_setMaxStackSize(JNIEnv* env, jobject type, jlong context_, jlong stackSize) {
  (void)type;
  Context* context = reinterpret_cast<Context*>(context_);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return;
  }
  context->setMaxStackSize(env, stackSize);
}

extern "C" JNIEXPORT jstring JNICALL
Java_app_cash_zipline_JniCallChannel_call(JNIEnv* env, jobject thiz, jlong _context,
                                          jlong instance, jstring callJson,
                                          jobjectArray buffers) {
  (void)thiz;
  Context* context = reinterpret_cast<Context*>(_context);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return nullptr;
  }

  const InboundCallChannel* channel = reinterpret_cast<const InboundCallChannel*>(instance);
  if (!channel) {
    throwJavaException(env, "java/lang/IllegalStateException", "Invalid JavaScript object");
    return nullptr;
  }

  return channel->call(context, env, callJson, buffers);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_app_cash_zipline_JniCallChannel_takeResultBuffers(JNIEnv* env, jobject thiz, jlong _context,
                                                       jlong instance) {
  (void)thiz;
  Context* context = reinterpret_cast<Context*>(_context);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return nullptr;
  }

  const InboundCallChannel* channel = reinterpret_cast<const InboundCallChannel*>(instance);
  if (!channel) {
    throwJavaException(env, "java/lang/IllegalStateException", "Invalid JavaScript object");
    return nullptr;
  }

  return channel->takeResultBuffers(context, env);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_app_cash_zipline_JniCallChannel_disconnect(JNIEnv* env, jobject thiz, jlong _context,
                                                jlong instance, jstring instanceName) {
  (void)thiz;
  Context* context = reinterpret_cast<Context*>(_context);
  if (!context) {
    throwJavaException(env, "java/lang/IllegalStateException", "QuickJs instance was closed");
    return JNI_FALSE;
  }

  const InboundCallChannel* channel = reinterpret_cast<const InboundCallChannel*>(instance);
  if (!channel) {
    throwJavaException(env, "java/lang/IllegalStateException", "Invalid JavaScript object");
    return JNI_FALSE;
  }

  return channel->disconnect(context, env, instanceName);
}
