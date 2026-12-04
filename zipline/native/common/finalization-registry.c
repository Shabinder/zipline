/*
 * Copyright (C) 2022 Block, Inc.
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
#include "../quickjs/quickjs.h"
#include "finalization-registry.h"
#include <stdlib.h>
#include <string.h>

// This file implements a subset of the FinalizationRegistry API on QuickJS.
// https://developer.mozilla.org/en-US/docs/Web/JavaScript/Reference/Global_Objects/FinalizationRegistry
//
// It works by adding a `__app_cash_zipline_finalizer` property on registered instances. This
// property exists solely to get garbage collected when its referencing object is garbage collected.
// It is an error to access this property directly.
//
// This mechanism uses a C function to create the finalizer and another to get called back during
// garbage collection. The rest is implemented in regular JavaScript.

static JSClassID finalizerClassId = 0;
static JSClassID finalizerStateClassId = 0;
static const char *kFinalizerStateProp = "__app_cash_zipline_finalizer_state";

typedef struct FinalizerContextState {
  JSContext *jsContext;
  int refCount;
} FinalizerContextState;

typedef struct FinalizerOpaque {
  FinalizerContextState *state;
  int id;
} FinalizerOpaque;

static void releaseFinalizerContextState(FinalizerContextState *state) {
  if (!state) return;
  state->refCount--;
  if (state->refCount <= 0) {
    free(state);
  }
}

static void jsFinalizerStateCollected(JSRuntime *jsRuntime, JSValue val) {
  (void)jsRuntime;
  FinalizerContextState *state =
      (FinalizerContextState *)JS_GetOpaque(val, finalizerStateClassId);
  if (state) {
    JS_SetOpaque(val, NULL);
    state->jsContext = NULL;
    releaseFinalizerContextState(state);
  }
}

/*
 * This is invoked by QuickJS when an instance of our special Finalizer class is garbage collected.
 */
static void jsFinalizerCollected(JSRuntime *jsRuntime, JSValue val) {
  FinalizerOpaque *finalizerOpaque = (FinalizerOpaque *)JS_GetOpaque(val, finalizerClassId);
  if (!finalizerOpaque) return;
  JS_SetOpaque(val, NULL);

  FinalizerContextState *state = finalizerOpaque->state;
  if (state && state->jsContext != NULL) {
    JSContext *jsContext = state->jsContext;
    JSValue global = JS_GetGlobalObject(jsContext);

    // Don't dereference the global object if QuickJS is shutting down.
    if (JS_IsLiveObject(jsRuntime, global)) {
      const JSAtom enqueueFinalizerName = JS_NewAtom(jsContext, "app_cash_zipline_enqueueFinalizer");

      JSValueConst arguments[1];
      arguments[0] = JS_NewInt32(jsContext, finalizerOpaque->id);

      JSValue ret = JS_Invoke(jsContext, global, enqueueFinalizerName, 1, arguments);
      JS_FreeValue(jsContext, ret);
      JS_FreeValue(jsContext, arguments[0]);
      JS_FreeAtom(jsContext, enqueueFinalizerName);
    }

    JS_FreeValue(jsContext, global);
  }

  releaseFinalizerContextState(state);
  free(finalizerOpaque);
}

static JSValue jsNewFinalizer(
    JSContext *jsContext,
    JSValueConst this_val,
    int argc,
    JSValueConst *argv,
    int magic,
    JSValue *func_data
) {
  (void)this_val;
  (void)magic;
  if (argc != 1) {
    return JS_ThrowSyntaxError(jsContext, "Unexpected argument count");
  }

  JSValueConst idValue = argv[0];
  int32_t id;
  if (!JS_IsNumber(idValue) || JS_ToInt32(jsContext, &id, idValue)) {
    return JS_ThrowSyntaxError(jsContext, "id is not an number");
  }

  FinalizerContextState *state =
      (FinalizerContextState *)JS_GetOpaque(func_data[0], finalizerStateClassId);
  if (!state) {
    return JS_ThrowInternalError(jsContext, "Finalizer state unavailable");
  }

  JSValue result = JS_NewObjectClass(jsContext, finalizerClassId);
  if (JS_IsException(result)) {
    return result;
  }

  FinalizerOpaque *finalizerOpaque = (FinalizerOpaque *)malloc(sizeof(FinalizerOpaque));
  if (!finalizerOpaque) {
    JS_FreeValue(jsContext, result);
    return JS_ThrowOutOfMemory(jsContext);
  }
  state->refCount++;
  finalizerOpaque->state = state;
  finalizerOpaque->id = id;
  JS_SetOpaque(result, finalizerOpaque);

  return result;
}

static int compileAndExecuteJs(JSContext *jsContext, JSContext *jsContextForCompiling, const char *sourceCode) {
  int result = 1;

  // Fast path: when eval is enabled on jsContext (or same context passed), evaluate directly
  // without bytecode serialize/deserialize overhead.
  if (jsContextForCompiling == NULL || jsContextForCompiling == jsContext) {
    JSValue bootstrapResult = JS_Eval(jsContext, sourceCode, strlen(sourceCode),
                                      "finalization-registry.c", JS_EVAL_FLAG_STRICT);
    if (JS_IsException(bootstrapResult)) {
      result = -1;
    }
    JS_FreeValue(jsContext, bootstrapResult);
    return result;
  }

  JSValue compiledFunction = JS_Eval(jsContextForCompiling, sourceCode, strlen(sourceCode),
                                     "finalization-registry.c",
                                     JS_EVAL_FLAG_COMPILE_ONLY | JS_EVAL_FLAG_STRICT);

  if (JS_IsException(compiledFunction)) {
    result = -1;
  } else {
    size_t encodedFunctionLength = 0;
    uint8_t *encodedFunction = JS_WriteObject(jsContextForCompiling, &encodedFunctionLength, compiledFunction,
                                              JS_WRITE_OBJ_BYTECODE | JS_WRITE_OBJ_REFERENCE);
    JSValue runnableFunction = JS_ReadObject(jsContext, encodedFunction, encodedFunctionLength,
                                             JS_READ_OBJ_BYTECODE | JS_READ_OBJ_REFERENCE);
    js_free(jsContextForCompiling, encodedFunction);

    if (JS_IsException(runnableFunction) || JS_ResolveModule(jsContext, runnableFunction)) {
      result = -1;
    } else {
      JSValue bootstrapResult = JS_EvalFunction(jsContext, runnableFunction);
      if (JS_IsException(bootstrapResult)) {
        result = -1;
      }
      JS_FreeValue(jsContext, bootstrapResult);
    }
  }

  JS_FreeValue(jsContextForCompiling, compiledFunction);

  return result;
}

int installFinalizationRegistry(JSContext *jsContext, JSContext *jsContextForCompiling) {
  int result = 1;
  JSRuntime *jsRuntime = JS_GetRuntime(jsContext);

  if (finalizerClassId == 0) {
    JS_NewClassID(&finalizerClassId);
  }
  if (finalizerStateClassId == 0) {
    JS_NewClassID(&finalizerStateClassId);
  }

  // Register native classes once per JSRuntime (safe across multiple contexts on one runtime).
  if (!JS_IsRegisteredClass(jsRuntime, finalizerClassId)) {
    JSClassDef classDef;
    memset(&classDef, 0, sizeof(JSClassDef));
    classDef.class_name = "Finalizer";
    classDef.finalizer = jsFinalizerCollected;
    if (JS_NewClass(jsRuntime, finalizerClassId, &classDef) < 0) {
      return -1;
    }
  }
  if (!JS_IsRegisteredClass(jsRuntime, finalizerStateClassId)) {
    JSClassDef stateDef;
    memset(&stateDef, 0, sizeof(JSClassDef));
    stateDef.class_name = "FinalizerState";
    stateDef.finalizer = jsFinalizerStateCollected;
    if (JS_NewClass(jsRuntime, finalizerStateClassId, &stateDef) < 0) {
      return -1;
    }
  }

  // Define the runtime API in regular JavaScript.
  static const char *bootstrapJs =
    "class FinalizationRegistry {\n"
    "  static nextId = 1;\n"
    "  static idToFunction = {};\n"
    "\n"
    "  constructor(callback) {\n"
    "    this.callback = callback;\n"
    "  }\n"
    "\n"
    "  register(target, heldValue) {\n"
    "    const id = FinalizationRegistry.nextId++;\n"
    "    FinalizationRegistry.idToFunction[id] = () => { this.callback(heldValue) };\n"
    "    target.__app_cash_zipline_finalizer = app_cash_zipline_newFinalizer(id);\n"
    "  }\n"
    "}\n"
    "\n"
    "function app_cash_zipline_enqueueFinalizer(id) {\n"
    "  const f = FinalizationRegistry.idToFunction[id];\n"
    "  f();\n"
    "}\n";
  if (compileAndExecuteJs(jsContext, jsContextForCompiling, bootstrapJs) < 0) {
    result = -1;
  }

  JSValue stateObj = JS_NewObjectClass(jsContext, finalizerStateClassId);
  if (JS_IsException(stateObj)) {
    return -1;
  }
  FinalizerContextState *state = (FinalizerContextState *)malloc(sizeof(FinalizerContextState));
  if (!state) {
    JS_FreeValue(jsContext, stateObj);
    return -1;
  }
  state->jsContext = jsContext;
  state->refCount = 1;
  JS_SetOpaque(stateObj, state);

  JSValue global = JS_GetGlobalObject(jsContext);
  const JSAtom newFinalizerName = JS_NewAtom(jsContext, "app_cash_zipline_newFinalizer");
  JSValue newFinalizerFunction = JS_NewCFunctionData(jsContext, jsNewFinalizer, 1, 0, 1, &stateObj);

  // Store stateObj as a non-enumerable global property so detachFinalizationRegistry() can find it.
  if (JS_DefinePropertyValueStr(jsContext, global, kFinalizerStateProp, stateObj, 0) < 0) {
    result = -1;
  }
  if (JS_HasProperty(jsContext, global, newFinalizerName)
      || JS_SetProperty(jsContext, global, newFinalizerName, newFinalizerFunction) < 0) {
    JS_FreeValue(jsContext, newFinalizerFunction);
    result = -1;
  }
  JS_FreeAtom(jsContext, newFinalizerName);
  JS_FreeValue(jsContext, global);

  return result;
}

void detachFinalizationRegistry(JSContext *jsContext) {
  if (!jsContext || finalizerStateClassId == 0) return;
  JSValue global = JS_GetGlobalObject(jsContext);
  JSValue stateObj = JS_GetPropertyStr(jsContext, global, kFinalizerStateProp);
  if (JS_IsObject(stateObj)) {
    FinalizerContextState *state =
        (FinalizerContextState *)JS_GetOpaque(stateObj, finalizerStateClassId);
    if (state) {
      state->jsContext = NULL;
    }
  }
  JS_FreeValue(jsContext, stateObj);
  JS_FreeValue(jsContext, global);
}
