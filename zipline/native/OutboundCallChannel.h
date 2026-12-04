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
#ifndef QUICKJS_ANDROID_OUTBOUNDCALLCHANNEL_H
#define QUICKJS_ANDROID_OUTBOUNDCALLCHANNEL_H

#include <jni.h>
#include <string>
#include <vector>
#include "quickjs/quickjs.h"

class Context;
class SharedRuntime;

class OutboundCallChannel {
public:
  OutboundCallChannel(Context*, JNIEnv*, const char* name, jobject object, JSValueConst jsOutboundCallChannel);

  ~OutboundCallChannel();

  void detachContext() { context = nullptr; }

  static JSClassID classId();
  static JSValue call(JSContext* ctx, JSValueConst this_val, int argc, JSValueConst* argv);
  static JSValue takeResultBuffers(JSContext* ctx, JSValueConst this_val, int argc, JSValueConst* argv);
  static JSValue disconnect(JSContext* ctx, JSValueConst this_val, int argc, JSValueConst* argv);

private:
  SharedRuntime* runtime;
  Context* context;
  const std::string name;
  jobject javaThis;
  jclass callChannelClass;
  jmethodID callMethod;
  jmethodID takeResultBuffersMethod;
  jmethodID disconnectMethod;
  std::vector<JSCFunctionListEntry> functions;
};

#endif //QUICKJS_ANDROID_OUTBOUNDCALLCHANNEL_H
