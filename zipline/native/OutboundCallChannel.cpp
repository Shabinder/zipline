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
#include <assert.h>
#include <mutex>
#include "OutboundCallChannel.h"
#include "Context.h"
#include "ExceptionThrowers.h"

JSClassID OutboundCallChannel::classId() {
  static JSClassID id = 0;
  static std::once_flag once;
  std::call_once(once, []() {
    JS_NewClassID(&id);
  });
  return id;
}

OutboundCallChannel::OutboundCallChannel(Context* c, JNIEnv* env, const char* name, jobject object,
                                         JSValueConst jsOutboundCallChannel)
    : runtime(c->sharedRuntime),
      context(c),
      name(name),
      javaThis(env->NewGlobalRef(object)),
      callChannelClass(static_cast<jclass>(env->NewGlobalRef(env->FindClass("app/cash/zipline/internal/bridge/CallChannel")))),
      callMethod(env->GetMethodID(callChannelClass, "call", "(Ljava/lang/String;[[B)Ljava/lang/String;")),
      takeResultBuffersMethod(env->GetMethodID(callChannelClass, "takeResultBuffers", "()[[B")),
      disconnectMethod(env->GetMethodID(callChannelClass, "disconnect", "(Ljava/lang/String;)Z")) {
  functions.push_back(JS_CFUNC_DEF("call", 2, OutboundCallChannel::call));
  functions.push_back(JS_CFUNC_DEF("takeResultBuffers", 0, OutboundCallChannel::takeResultBuffers));
  functions.push_back(JS_CFUNC_DEF("disconnect", 1, OutboundCallChannel::disconnect));
  if (!env->ExceptionCheck()) {
    JS_SetPropertyFunctionList(context->jsContext, jsOutboundCallChannel, functions.data(), functions.size());
  }
}

OutboundCallChannel::~OutboundCallChannel() {
  if (context != nullptr) {
    context->onOutboundCallChannelDestroyed(this);
  }
  auto env = runtime->getEnv();
  env->DeleteGlobalRef(javaThis);
  env->DeleteGlobalRef(callChannelClass);
}

JSValue
OutboundCallChannel::call(JSContext* ctx, JSValueConst this_val, int argc, JSValueConst* argv) {
  auto channel = reinterpret_cast<const OutboundCallChannel*>(
      JS_GetOpaque(this_val, OutboundCallChannel::classId()));
  if (!channel) {
    return JS_ThrowReferenceError(ctx, "Not an OutboundCallChannel");
  }
  auto context = channel->context;
  if (!context) {
    return JS_ThrowReferenceError(ctx, "QuickJs closed");
  }

  // argc is what the caller passed; QuickJS pads argv with undefined up to the declared arity, so
  // a guest calling call(json) with no buffers is legal and means an empty list.
  assert(argc >= 1);

  auto env = context->getEnv();
  env->PushLocalFrame(4);
  jvalue args[2];
  args[0].l = context->toJavaString(env, argv[0]);
  args[1].l = context->toJavaByteArrayArray(env, argv[1]);

  JSValue jsResult;
  if (env->ExceptionCheck() || args[1].l == nullptr) {
    jsResult = context->throwJavaExceptionFromJs(env);
    env->PopLocalFrame(nullptr);
    return jsResult;
  }

  jstring javaResult = static_cast<jstring>(env->CallObjectMethodA(
      channel->javaThis, channel->callMethod, args));
  if (!env->ExceptionCheck()) {
    jsResult = context->toJsString(env, javaResult);
  } else {
    jsResult = context->throwJavaExceptionFromJs(env);
  }
  env->PopLocalFrame(nullptr);
  return jsResult;
}

JSValue
OutboundCallChannel::takeResultBuffers(JSContext* ctx, JSValueConst this_val, int argc,
                                       JSValueConst* argv) {
  auto channel = reinterpret_cast<const OutboundCallChannel*>(
      JS_GetOpaque(this_val, OutboundCallChannel::classId()));
  if (!channel) {
    return JS_ThrowReferenceError(ctx, "Not an OutboundCallChannel");
  }
  auto context = channel->context;
  if (!context) {
    return JS_ThrowReferenceError(ctx, "QuickJs closed");
  }

  auto env = context->getEnv();
  env->PushLocalFrame(2);
  jobjectArray javaResult = static_cast<jobjectArray>(env->CallObjectMethod(
      channel->javaThis, channel->takeResultBuffersMethod));
  JSValue jsResult;
  if (!env->ExceptionCheck()) {
    jsResult = context->toJsInt8ArrayArray(env, javaResult);
  } else {
    jsResult = context->throwJavaExceptionFromJs(env);
  }
  env->PopLocalFrame(nullptr);
  return jsResult;
}

JSValue
OutboundCallChannel::disconnect(JSContext* ctx, JSValueConst this_val, int argc, JSValueConst* argv) {
  auto channel = reinterpret_cast<const OutboundCallChannel*>(
      JS_GetOpaque(this_val, OutboundCallChannel::classId()));
  if (!channel) {
    return JS_ThrowReferenceError(ctx, "Not an OutboundCallChannel");
  }
  auto context = channel->context;
  if (!context) {
    return JS_ThrowReferenceError(ctx, "QuickJs closed");
  }

  assert(argc == 1);

  auto env = context->getEnv();
  env->PushLocalFrame(argc + 1);
  jvalue args[1];
  args[0].l = context->toJavaString(env, argv[0]);

  jboolean javaResult = env->CallBooleanMethodA(
      channel->javaThis, channel->disconnectMethod, args);
  JSValue jsResult;
  if (!env->ExceptionCheck()) {
    jsResult = JS_NewBool(context->jsContext, javaResult);
  } else {
    jsResult = context->throwJavaExceptionFromJs(env);
  }
  env->PopLocalFrame(nullptr);
  return jsResult;
}
