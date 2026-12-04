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
#ifndef QUICKJS_ANDROID_CONTEXT_H
#define QUICKJS_ANDROID_CONTEXT_H

#include <atomic>
#include <jni.h>
#include <string>
#include <vector>
#include <unordered_map>
#include "quickjs/quickjs.h"

class InboundCallChannel;
class OutboundCallChannel;
class Context;

/**
 * Reference-counted owner of a QuickJS JSRuntime and its shared JNI class/method cache.
 *
 * A standalone QuickJs instance owns a private SharedRuntime (refCount == 1).
 * A QuickJsRuntime holds one reference (refCount == 1) and each child Context created via
 * newContext() retains an additional reference so sibling contexts remain valid even if the
 * QuickJsRuntime handle is closed before all child contexts are closed.
 */
class SharedRuntime {
public:
  explicit SharedRuntime(JNIEnv* env);
  ~SharedRuntime();

  void retain();
  void release();

  JNIEnv* getEnv() const;
  jobject memoryUsage(JNIEnv* env);
  void setMemoryLimit(jlong limit);
  void setGcThreshold(jlong gcThreshold);
  void setMaxStackSize(jlong stackSize);
  void gc();
  jint executePendingJobs(JNIEnv* env);

  void setInterruptHandler(JNIEnv* env, Context* owner, jobject newInterruptHandler);
  void clearInterruptHandlerIfOwner(JNIEnv* env, Context* owner);
  int pollInterruptHandler();

  void throwJsException(JNIEnv* env, JSContext* jsContext) const;
  jstring toJavaString(JNIEnv* env, JSContext* jsContext, const JSValueConst& value) const;

  JavaVM* javaVm;
  const jint jniVersion;
  JSRuntime* jsRuntime;
  std::atomic<int> refCount;

  jclass booleanClass;
  jclass integerClass;
  jclass doubleClass;
  jclass objectClass;
  jclass byteArrayClass;
  jclass memoryUsageClass;
  jclass quickJsExceptionClass;
  jclass interruptHandlerClass;
  jmethodID booleanValueOf;
  jmethodID integerValueOf;
  jmethodID doubleValueOf;
  jmethodID memoryUsageConstructor;
  jmethodID quickJsExceptionConstructor;
  jmethodID quickJsExceptionAddStack;
  jmethodID interruptHandlerPoll;

  Context* interruptOwner;
  jobject interruptHandler;
};

class Context {
public:
  explicit Context(JNIEnv* env);
  Context(JNIEnv* env, SharedRuntime* sharedRuntime);
  ~Context();

  InboundCallChannel* getInboundCallChannel(JNIEnv*, jstring name);
  void setOutboundCallChannel(JNIEnv*, jstring name, jobject callChannel);
  void onOutboundCallChannelDestroyed(OutboundCallChannel* channel);

  jobject execute(JNIEnv*, jbyteArray byteCode);
  jobject evaluate(JNIEnv*, jstring source, jstring file);
  jbyteArray compile(JNIEnv*, jstring source, jstring file);
  void setInterruptHandler(JNIEnv* env, jobject interruptHandler);
  jobject memoryUsage(JNIEnv*);
  void setMemoryLimit(JNIEnv* env, jlong limit);
  void setGcThreshold(JNIEnv* env, jlong gcThreshold);
  void gc(JNIEnv* env);
  void setMaxStackSize(JNIEnv* env, jlong stackSize);
  jint executePendingJobs(JNIEnv* env);

  jobject toJavaObject(JNIEnv*, const JSValue& value, bool throwOnUnsupportedType = true);
  void throwJsException(JNIEnv*, const JSValue& value) const;
  JSValue throwJavaExceptionFromJs(JNIEnv*) const;

  JNIEnv* getEnv() const;

  std::string toCppString(JNIEnv* env, jstring string) const;
  JSValue toJsString(JNIEnv* env, jstring string) const;
  jstring toJavaString(JNIEnv* env, const JSValueConst& value) const;

  JSValue toJsInt8ArrayArray(JNIEnv* env, jobjectArray buffers) const;
  jobjectArray toJavaByteArrayArray(JNIEnv* env, const JSValueConst& value) const;

  SharedRuntime* sharedRuntime;
  JSRuntime* jsRuntime;
  JSContext* jsContext;
  JSAtom lengthAtom;
  JSAtom callAtom;
  JSAtom takeResultBuffersAtom;
  JSAtom disconnectAtom;
  std::vector<InboundCallChannel*> callChannels;
  std::vector<OutboundCallChannel*> outboundCallChannels;
  std::unordered_map<std::string, jclass> globalReferences;

private:
  void initContext(JNIEnv* env);
};

#endif //QUICKJS_ANDROID_CONTEXT_H
