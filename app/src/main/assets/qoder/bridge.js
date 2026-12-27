/**
 * Qoder 加密组件 · wasm-bindgen 胶水层
 *
 * 这段 JS 在 App 内的隐藏 WebView 里运行，用来驱动 qoder-auth-wasm.wasm。
 *
 * ## 为什么用 WebView 而不是 wasm3
 *
 * 这个 wasm 是 **Rust 经 wasm-bindgen 编译**的，它的导入表不只是计算，
 * 还需要一整套 **JS 运行时对象**：
 *   · 对象表（pushObject / takeObject，按索引引用 JS 值）
 *   · Map、Uint8Array（构造函数与原型方法）
 *   · crypto.getRandomValues（加密用的随机源）
 *   · __wbg_call（wasm 回调 JS 函数）
 *
 * 用 wasm3 这类纯 C 解释器，等于要在 C 里把这套 ABI 重造一遍 ——
 * 工作量大、且任何一处语义偏差都会变成 Rust 侧的 `unreachable` panic，
 * 堆栈里只有一行「unreachable」，几乎无法排查。
 *
 * WebView 本身就是 JS 引擎，直接跑官方胶水层，零 C 代码、零编译，
 * 语义与 Node 下一致。
 *
 * ## 通信方式：JavascriptInterface 回调，不是 evaluateJavascript 返回值
 *
 * 所有对 Kotlin 的回复都走 `QoderBridge.onResult(requestId, json)`。
 *
 * ⚠️ **不要**改成「让 evaluateJavascript 直接返回结果」：
 * 这里的加载与加密全是异步（Promise），而 `evaluateJavascript` 只做
 * **JSON 序列化**，遇到 Promise 会返回 `{}` —— 表现为
 * 「组件莫名其妙初始化失败」且没有任何错误信息。这个坑踩过一次了。
 *
 * 出处：dsh-our-free-model（MIT）vendor/channel-pack 的 wasm 胶水层，
 * 按 Android WebView 环境做了最小适配。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */

(function () {
  'use strict';

  var gluePromise = null;

  // ---------- 结果回传 ----------

  function reply(requestId, obj) {
    try {
      var json = JSON.stringify(obj);
      if (window.QoderBridge && window.QoderBridge.onResult) {
        window.QoderBridge.onResult(requestId, json);
      }
    } catch (e) {
      try {
        if (window.QoderBridge && window.QoderBridge.onResult) {
          window.QoderBridge.onResult(
            requestId,
            JSON.stringify({ ok: false, error: 'reply failed: ' + describeError(e) })
          );
        }
      } catch (ignored) { /* 无路可走 */ }
    }
  }

  /** 把异常展开成可读文本（含 stack 前几帧），便于定位 */
  function describeError(e) {
    if (!e) return 'unknown';
    if (typeof e === 'string') return e;
    var msg = e.message || String(e);
    var stack = e.stack ? (' @ ' + String(e.stack).split('\n').slice(1, 4).join(' | ')) : '';
    return msg + stack;
  }

  // ---------- 随机源 ----------

  function fillRandom(bytes) {
    try {
      if (typeof crypto !== 'undefined' && crypto.getRandomValues) {
        crypto.getRandomValues(bytes);
        return bytes;
      }
    } catch (e) { /* 回落 */ }
    for (var i = 0; i < bytes.length; i++) {
      bytes[i] = Math.floor(Math.random() * 256);
    }
    return bytes;
  }

  function base64ToBytes(b64) {
    var bin = atob(b64);
    var out = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }

  // ---------- wasm-bindgen 胶水层（忠实移植 Node 版）----------

  function createGlue(bytes) {
    return WebAssembly.compile(bytes).then(function (module) {
      var exports = {};
      var cachedHeap = null;
      var cachedView = null;

      var decoder = new TextDecoder('utf-8', { ignoreBOM: true, fatal: true });
      var encoder = new TextEncoder();

      function heap() {
        if (cachedHeap === null || cachedHeap.byteLength === 0) {
          cachedHeap = new Uint8Array(exports.memory.buffer);
        }
        return cachedHeap;
      }
      function view() {
        if (cachedView === null || cachedView.buffer !== exports.memory.buffer) {
          cachedView = new DataView(exports.memory.buffer);
        }
        return cachedView;
      }
      function readString(ptr, len) {
        return decoder.decode(heap().subarray(ptr >>> 0, (ptr >>> 0) + len));
      }

      var objects = new Array(1024).fill(undefined);
      objects.push(undefined, null, true, false);
      var firstFree = objects.length;

      function heapObject(index) { return objects[index]; }
      function pushObject(value) {
        if (firstFree === objects.length) objects.push(objects.length + 1);
        var index = firstFree;
        firstFree = objects[index];
        objects[index] = value;
        return index;
      }
      function takeObject(index) {
        var value = heapObject(index);
        if (index >= 1028) {
          objects[index] = firstFree;
          firstFree = index;
        }
        return value;
      }

      var lastLength = 0;
      function writeString(text) {
        var encoded = encoder.encode(text);
        var ptr = exports.__wbindgen_export2(encoded.length, 1) >>> 0;
        heap().subarray(ptr, ptr + encoded.length).set(encoded);
        lastLength = encoded.length;
        return ptr;
      }

      function callString(invoke) {
        var ptr = 0, len = 0;
        var stack = exports.__wbindgen_add_to_stack_pointer(-16);
        try {
          invoke(stack);
          var v = view();
          ptr = v.getInt32(stack + 0, true);
          len = v.getInt32(stack + 4, true);
          var isError = v.getInt32(stack + 12, true);
          if (isError) throw takeObject(v.getInt32(stack + 8, true));
          return readString(ptr, len);
        } finally {
          exports.__wbindgen_add_to_stack_pointer(16);
          if (ptr) exports.__wbindgen_export4(ptr, len, 1);
        }
      }

      function callPointer(invoke) {
        var stack = exports.__wbindgen_add_to_stack_pointer(-16);
        try {
          invoke(stack);
          var v = view();
          var ptr = v.getInt32(stack + 0, true);
          var isError = v.getInt32(stack + 8, true);
          if (isError) throw takeObject(v.getInt32(stack + 4, true));
          return ptr;
        } finally {
          exports.__wbindgen_add_to_stack_pointer(16);
        }
      }

      function guard(fn, args) {
        try {
          fn.apply(null, args);
        } catch (error) {
          exports.__wbindgen_export(pushObject(error));
        }
      }

      var imports = {
        __wbindgen_object_drop_ref: function (a) { takeObject(a); },
        __wbindgen_object_clone_ref: function (a) { return pushObject(heapObject(a)); },
        __wbindgen_cast_0000000000000001: function (a, e) {
          return pushObject(heap().subarray(a >>> 0, (a >>> 0) + e));
        },
        __wbindgen_cast_0000000000000002: function (a, e) {
          return pushObject(readString(a, e));
        },
        __wbg_set_08463b1df38a7e29: function (a, e, t) {
          return pushObject(heapObject(a).set(heapObject(e), heapObject(t)));
        },
        // ⚠️ 这两个签名方向相反：一个写 wasm 内存，一个调 JS 对象。写反会 Rust panic
        __wbg_getRandomValues_d49329ff89a07af1: function () {
          var args = arguments;
          guard(function (x, y) {
            fillRandom(heap().subarray(x >>> 0, (x >>> 0) + y));
          }, args);
        },
        __wbg_getRandomValues_c44a50d8cfdaebeb: function () {
          var args = arguments;
          guard(function (x, y) {
            var target = heapObject(x);
            if (target && target.getRandomValues) target.getRandomValues(heapObject(y));
            else fillRandom(heapObject(y));
          }, args);
        },
        __wbg_crypto_38df2bab126b63dc: function (a) {
          return pushObject(heapObject(a).crypto);
        },
        __wbg_process_44c7a14e11e9f69e: function (a) { return pushObject(heapObject(a).process); },
        __wbg_versions_276b2795b1c6a219: function (a) { return pushObject(heapObject(a).versions); },
        __wbg_node_84ea875411254db1: function (a) { return pushObject(heapObject(a).node); },
        __wbg_require_b4edbdcf3e2a1ef0: function () {
          var args = arguments;
          guard(function () { return pushObject(module); }, args);
        },
        __wbg_msCrypto_bd5a034af96bcba6: function (a) {
          return pushObject(heapObject(a).msCrypto);
        },
        __wbg_randomFillSync_6c25eac9869eb53c: function () {
          var args = arguments;
          guard(function (x, y) {
            var target = heapObject(x);
            if (target && target.randomFillSync) target.randomFillSync(takeObject(y));
          }, args);
        },
        __wbg_call_d578befcc3145dee: function () {
          var args = arguments;
          guard(function (fn, self, arg) {
            var target = heapObject(fn);
            pushObject(target.call(heapObject(self), heapObject(arg)));
          }, args);
        },
        __wbg_new_with_length_9cedd08484b73942: function (a) {
          return pushObject(new Uint8Array(a >>> 0));
        },
        __wbg_length_0c32cb8543c8e4c8: function (a) { return heapObject(a).length; },
        __wbg_prototypesetcall_3e05eb9545565046: function (a, e, t) {
          Uint8Array.prototype.set.call(
            heap().subarray(a >>> 0, (a >>> 0) + e),
            heapObject(t)
          );
        },
        __wbg_subarray_0f98d3fb634508ad: function (a, e, t) {
          return pushObject(heapObject(a).subarray(e >>> 0, t >>> 0));
        },
        __wbg_new_99cabae501c0a8a0: function () { return pushObject(new Map()); },
        __wbg_now_88621c9c9a4f3ffc: function () { return Date.now(); },
        __wbg_static_accessor_GLOBAL_THIS_a1248013d790bf5f: function () {
          return pushObject(globalThis);
        },
        __wbg_static_accessor_GLOBAL_f2e0f995a21329ff: function () {
          return pushObject(globalThis);
        },
        __wbg_static_accessor_SELF_24f78b6d23f286ea: function () {
          return globalThis.self === undefined ? 0 : pushObject(globalThis.self);
        },
        __wbg_static_accessor_WINDOW_59fd959c540fe405: function () {
          return globalThis.window === undefined ? 0 : pushObject(globalThis.window);
        },
        __wbg___wbindgen_throw_81fc77679af83bc6: function (p, l) {
          throw new Error(readString(p, l));
        },
        __wbg_Error_2e59b1b37a9a34c3: function (p, l) {
          return pushObject(new Error(readString(p, l)));
        },
        __wbg___wbindgen_is_object_40c5a80572e8f9d3: function (id) {
          var v = heapObject(id);
          return typeof v === 'object' && v !== null;
        },
        __wbg___wbindgen_is_string_b29b5c5a8065ba1a: function (id) {
          return typeof heapObject(id) === 'string';
        },
        __wbg___wbindgen_is_function_49868bde5eb1e745: function (id) {
          return typeof heapObject(id) === 'function';
        },
        __wbg___wbindgen_is_undefined_c0cca72b82b86f4d: function (id) {
          return heapObject(id) === undefined;
        }
      };

      return WebAssembly.instantiate(module, { './qoder_auth_wasm_bg.js': imports })
        .then(function (instance) {
          exports = instance.exports;
          return {
            exports: exports,
            heap: heap,
            view: view,
            readString: readString,
            writeString: writeString,
            lastLength: function () { return lastLength; },
            heapObject: heapObject,
            pushObject: pushObject,
            takeObject: takeObject,
            callString: callString,
            callPointer: callPointer
          };
        });
    });
  }

  function ensureGlue(b64) {
    if (gluePromise) return gluePromise;
    gluePromise = createGlue(base64ToBytes(b64));
    // 失败时清掉，允许下次重试
    gluePromise.catch(function () { gluePromise = null; });
    return gluePromise;
  }

  // ---------- 对外接口（全部异步回调，不返回值）----------

  /**
   * 加载 WASM。
   * @param requestId 回传用标识
   * @param bytesBase64 WASM 的 base64
   */
  window.qoderLoad = function (requestId, bytesBase64) {
    try {
      ensureGlue(bytesBase64).then(function (g) {
        reply(requestId, { ok: true, exports: Object.keys(g.exports) });
      }).catch(function (e) {
        reply(requestId, { ok: false, error: describeError(e) });
      });
    } catch (e) {
      reply(requestId, { ok: false, error: 'sync: ' + describeError(e) });
    }
  };

  /**
   * 生成运行时鉴权字段。
   * @param payloadJson {uid, security_oauth_token, organization_id, ...}
   */
  window.qoderAuthFields = function (requestId, payloadJson) {
    if (!gluePromise) {
      reply(requestId, { ok: false, error: 'wasm 未加载' });
      return;
    }
    gluePromise.then(function (g) {
      try {
        var raw = g.callString(function (stack) {
          var a = g.writeString(payloadJson);
          g.exports.generate_runtime_auth_fields(stack, a, g.lastLength());
        });
        reply(requestId, { ok: true, data: raw });
      } catch (e) {
        reply(requestId, { ok: false, error: describeError(e) });
      }
    }).catch(function (e) {
      reply(requestId, { ok: false, error: describeError(e) });
    });
  };

  /**
   * 构造加密推理请求。
   * @param opts {machineId, clientVersion, userInfoJson, metadataJson, host, bodyJson, modelKey, source}
   */
  window.qoderPrepare = function (requestId, opts) {
    if (!gluePromise) {
      reply(requestId, { ok: false, error: 'wasm 未加载' });
      return;
    }
    gluePromise.then(function (g) {
      try {
        var context = g.callPointer(function (stack) {
          var machine = g.writeString(opts.machineId);
          var machineLen = g.lastLength();
          var ver = g.writeString(opts.clientVersion);
          var verLen = g.lastLength();
          var info = g.writeString(opts.userInfoJson);
          var infoLen = g.lastLength();
          var meta = g.writeString(opts.metadataJson);
          var metaLen = g.lastLength();
          g.exports.qodercontext_new(
            stack,
            machine, machineLen,
            ver, verLen,
            info, infoLen,
            meta, metaLen
          );
        });

        var result = g.callPointer(function (stack) {
          var host = g.writeString(opts.host);
          var hostLen = g.lastLength();
          var body = g.writeString(opts.bodyJson);
          var bodyLen = g.lastLength();
          var key = g.writeString(opts.modelKey);
          var keyLen = g.lastLength();
          var source = g.writeString(opts.source || 'system');
          var sourceLen = g.lastLength();
          g.exports.qodercontext_prepareInferRequest(
            stack,
            context,
            host, hostLen,
            body, bodyLen,
            key, keyLen,
            source, sourceLen
          );
        });

        var headerMap = g.takeObject(g.exports.requestresult_headers(result));
        var headers = {};
        if (headerMap instanceof Map) {
          headerMap.forEach(function (v, k) { headers[String(k)] = String(v); });
        }

        function readResultString(invoke) {
          var out = '';
          var v = g.view();
          var stack = g.exports.__wbindgen_add_to_stack_pointer(-16);
          try {
            invoke(stack, result);
            var ptr = v.getInt32(stack + 0, true);
            var len = v.getInt32(stack + 4, true);
            out = ptr ? g.readString(ptr, len) : '';
          } finally {
            g.exports.__wbindgen_add_to_stack_pointer(16);
          }
          return out;
        }

        var url = readResultString(function (s, p) {
          g.exports.requestresult_url(s, p);
        });
        var body = readResultString(function (s, p) {
          g.exports.requestresult_body(s, p);
        });

        try { g.exports.__wbg_requestresult_free(result); } catch (e) { /* 老版本可能没有 */ }
        try { g.exports.__wbg_qodercontext_free(context); } catch (e) { /* 同上 */ }

        reply(requestId, { ok: true, url: url, headers: headers, body: body });
      } catch (e) {
        reply(requestId, { ok: false, error: describeError(e) });
      }
    }).catch(function (e) {
      reply(requestId, { ok: false, error: describeError(e) });
    });
  };
})();
