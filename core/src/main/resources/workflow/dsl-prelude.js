(function (global) {
  var mode = global.__flowloomDslMode || 'execute';
  var runtimeParams = global.__flowloomParams || {};
  var rawEnv = global.__flowloomEnv && typeof global.__flowloomEnv === 'object' ? global.__flowloomEnv : {};
  var rawRuntimeEnv = global.__flowloomRuntimeEnv && typeof global.__flowloomRuntimeEnv === 'object' ? global.__flowloomRuntimeEnv : {};
  var captureSpec = typeof global.__flowloomCaptureSpec === 'function' ? global.__flowloomCaptureSpec : null;
  var stepBeginFn = typeof global.__flowloomStepBegin === 'function' ? global.__flowloomStepBegin : null;
  var stepEndFn = typeof global.__flowloomStepEnd === 'function' ? global.__flowloomStepEnd : null;
  var sleepHostFn = typeof global.__flowloomSleep === 'function' ? global.__flowloomSleep : null;
  var runJobsHostFn = typeof global.__flowloomRunJobs === 'function' ? global.__flowloomRunJobs : null;
  var fetchStartHostFn = typeof global.__flowloomFetchStart === 'function' ? global.__flowloomFetchStart : null;
  var fetchPollHostFn = typeof global.__flowloomFetchPoll === 'function' ? global.__flowloomFetchPoll : null;
  var fetchAbortHostFn = typeof global.__flowloomFetchAbort === 'function' ? global.__flowloomFetchAbort : null;
  var bufferToTextHostFn = typeof global.__flowloomBufferToText === 'function' ? global.__flowloomBufferToText : null;
  var textToBufferHostFn = typeof global.__flowloomTextToBuffer === 'function' ? global.__flowloomTextToBuffer : null;
  var runDagHostFn = typeof global.__flowloomRunDag === 'function' ? global.__flowloomRunDag : null;
  var dagWorkerResultFn = typeof global.__flowloomDagWorkerResult === 'function' ? global.__flowloomDagWorkerResult : null;
  var targetStepIndex = typeof global.__flowloomTargetStepIndex === 'number' ? global.__flowloomTargetStepIndex : -1;
  var initialStepOutputs = global.__flowloomStepOutputs && typeof global.__flowloomStepOutputs === 'object' ? global.__flowloomStepOutputs : null;
  var execMeta = global.execution || { runId: '', taskId: '', runNumber: 0, message: null, agentId: null, agentTags: [], triggerSource: 'MANUAL', chainDepth: 0, event: null };
  var emitFn = typeof global.emitEvent === 'function' ? global.emitEvent : function () { return 0; };
  var triggerFn = typeof global.triggerTask === 'function' ? global.triggerTask : function () { return null; };
  var consoleObj = global.console || {
    debug: function () {},
    log: function () {},
    info: function () {},
    warn: function () {},
    error: function () {}
  };

  try { delete global.__flowloomDslMode; } catch (e) {}
  try { delete global.__flowloomParams; } catch (e) {}
  try { delete global.__flowloomEnv; } catch (e) {}
  try { delete global.__flowloomRuntimeEnv; } catch (e) {}
  try { delete global.__flowloomCaptureSpec; } catch (e) {}
  try { delete global.__flowloomStepBegin; } catch (e) {}
  try { delete global.__flowloomStepEnd; } catch (e) {}
  try { delete global.__flowloomSleep; } catch (e) {}
  try { delete global.__flowloomRunJobs; } catch (e) {}
  try { delete global.__flowloomFetchStart; } catch (e) {}
  try { delete global.__flowloomFetchPoll; } catch (e) {}
  try { delete global.__flowloomFetchAbort; } catch (e) {}
  try { delete global.__flowloomBufferToText; } catch (e) {}
  try { delete global.__flowloomTextToBuffer; } catch (e) {}
  try { delete global.__flowloomRunDag; } catch (e) {}
  try { delete global.__flowloomDagWorkerResult; } catch (e) {}
  try { delete global.__flowloomTargetStepIndex; } catch (e) {}
  try { delete global.__flowloomStepOutputs; } catch (e) {}

  function buildFrozenEnv(sourceMap) {
    var target = {};
    var keys = Object.keys(sourceMap);
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      if (k === 'get' || k === 'has' || k === 'all') {
        continue;
      }
      var v = sourceMap[k];
      target[k] = v === undefined || v === null ? '' : String(v);
    }
    Object.defineProperty(target, 'get', {
      value: function (key, defaultValue) {
        if (typeof key !== 'string' || !key || key === 'get' || key === 'has' || key === 'all') {
          return defaultValue;
        }
        if (Object.prototype.hasOwnProperty.call(target, key)) {
          return target[key];
        }
        return defaultValue;
      },
      enumerable: false,
      writable: false,
      configurable: false
    });
    Object.defineProperty(target, 'has', {
      value: function (key) {
        return typeof key === 'string' &&
          key !== '' &&
          key !== 'get' &&
          key !== 'has' &&
          key !== 'all' &&
          Object.prototype.hasOwnProperty.call(target, key);
      },
      enumerable: false,
      writable: false,
      configurable: false
    });
    Object.defineProperty(target, 'all', {
      value: function () {
        var copy = {};
        var ks = Object.keys(target);
        for (var j = 0; j < ks.length; j++) {
          copy[ks[j]] = target[ks[j]];
        }
        return copy;
      },
      enumerable: false,
      writable: false,
      configurable: false
    });
    return Object.freeze(target);
  }

  var envObj = buildFrozenEnv(rawEnv);
  var runtimeEnvObj = buildFrozenEnv(rawRuntimeEnv);
  Object.defineProperty(global, 'env', { value: envObj, enumerable: false, writable: false, configurable: false });
  Object.defineProperty(global, 'runtimeEnv', { value: runtimeEnvObj, enumerable: false, writable: false, configurable: false });

  var CANCEL_SENTINEL = '__FLOWLOOM_CANCELLED__';
  var TIMEOUT_SENTINEL = '__FLOWLOOM_TIMEOUT__';

  function isControlSentinel(err) {
    if (err === CANCEL_SENTINEL || err === TIMEOUT_SENTINEL) {
      return true;
    }
    var msg = err && err.message ? String(err.message) : String(err);
    return msg === CANCEL_SENTINEL || msg === TIMEOUT_SENTINEL;
  }

  function isPlainObject(val) {
    return val !== null && typeof val === 'object' && !Array.isArray(val);
  }

  function isPositiveInt(val) {
    return typeof val === 'number' && isFinite(val) && Math.floor(val) === val && val > 0;
  }

  function isNonNegativeInt(val) {
    return typeof val === 'number' && isFinite(val) && Math.floor(val) === val && val >= 0;
  }

  function normalizeAgentTags(rawTags) {
    if (rawTags === undefined || rawTags === null) {
      return [];
    }
    if (!Array.isArray(rawTags)) {
      throw new Error('workflow.agentTags must be an array of non-empty strings');
    }
    var seen = {};
    var normalized = [];
    for (var i = 0; i < rawTags.length; i++) {
      var item = rawTags[i];
      if (typeof item !== 'string' || !item.trim()) {
        throw new Error('Each item in workflow.agentTags must be a non-empty string');
      }
      var trimmed = item.trim();
      if (trimmed.length > 64) {
        throw new Error('workflow.agentTags item exceeds 64 characters: ' + trimmed);
      }
      var key = trimmed.toLowerCase();
      if (!seen[key]) {
        seen[key] = true;
        normalized.push(trimmed);
      }
    }
    if (normalized.length > 16) {
      throw new Error('workflow.agentTags cannot exceed 16 tags');
    }
    return normalized;
  }

  function normalizeDependsOn(rawDeps, label) {
    if (rawDeps === undefined || rawDeps === null) {
      return { explicit: false, list: [] };
    }
    if (!Array.isArray(rawDeps)) {
      throw new Error(label + '.dependsOn must be an array of step names');
    }
    var seen = {};
    var normalized = [];
    for (var i = 0; i < rawDeps.length; i++) {
      var item = rawDeps[i];
      if (typeof item !== 'string' || !item.trim()) {
        throw new Error('Each item in ' + label + '.dependsOn must be a non-empty step name');
      }
      var trimmed = item.trim();
      if (!seen[trimmed]) {
        seen[trimmed] = true;
        normalized.push(trimmed);
      }
    }
    return { explicit: true, list: normalized };
  }

  function validateDagAndTopoSort(normalizedSteps) {
    var nameToIndex = {};
    var i, j;
    for (i = 0; i < normalizedSteps.length; i++) {
      var sName = normalizedSteps[i].name;
      if (Object.prototype.hasOwnProperty.call(nameToIndex, sName)) {
        throw new Error('Duplicate step name in DAG workflow: "' + sName + '"');
      }
      nameToIndex[sName] = i;
    }

    for (i = 0; i < normalizedSteps.length; i++) {
      var st = normalizedSteps[i];
      for (j = 0; j < st.dependsOn.length; j++) {
        var depName = st.dependsOn[j];
        if (depName === st.name) {
          throw new Error('Step "' + st.name + '" cannot depend on itself');
        }
        if (!Object.prototype.hasOwnProperty.call(nameToIndex, depName)) {
          throw new Error('Step "' + st.name + '" depends on unknown step "' + depName + '"');
        }
      }
    }

    // 3-color DFS cycle detection with readable cycle path
    var color = []; // 0 = unvisited, 1 = visiting, 2 = visited
    for (i = 0; i < normalizedSteps.length; i++) {
      color.push(0);
    }
    var path = [];

    function dfs(idx) {
      color[idx] = 1;
      path.push(normalizedSteps[idx].name);
      var deps = normalizedSteps[idx].dependsOn;
      for (var k = 0; k < deps.length; k++) {
        var depIdx = nameToIndex[deps[k]];
        if (color[depIdx] === 1) {
          var cycleStart = path.indexOf(deps[k]);
          var cyclePath = path.slice(cycleStart).concat([deps[k]]).join(' -> ');
          throw new Error('Circular dependency detected in workflow steps: ' + cyclePath);
        }
        if (color[depIdx] === 0) {
          dfs(depIdx);
        }
      }
      path.pop();
      color[idx] = 2;
    }

    for (i = 0; i < normalizedSteps.length; i++) {
      if (color[i] === 0) {
        dfs(i);
      }
    }

    // Kahn's topological sort preserving declaration order for deterministic fallback
    var inDegree = [];
    var dependents = [];
    for (i = 0; i < normalizedSteps.length; i++) {
      inDegree.push(normalizedSteps[i].dependsOn.length);
      dependents.push([]);
    }
    for (i = 0; i < normalizedSteps.length; i++) {
      var sDeps = normalizedSteps[i].dependsOn;
      for (j = 0; j < sDeps.length; j++) {
        dependents[nameToIndex[sDeps[j]]].push(i);
      }
    }
    var queue = [];
    for (i = 0; i < normalizedSteps.length; i++) {
      if (inDegree[i] === 0) {
        queue.push(i);
      }
    }
    var topoOrder = [];
    while (queue.length > 0) {
      var curr = queue.shift();
      topoOrder.push(curr);
      var children = dependents[curr];
      for (j = 0; j < children.length; j++) {
        var child = children[j];
        inDegree[child]--;
        if (inDegree[child] === 0) {
          queue.push(child);
        }
      }
    }
    return {
      topoOrder: topoOrder,
      dependents: dependents
    };
  }

  function normalizeRetry(rawRetry, label) {
    if (rawRetry === undefined || rawRetry === null) {
      return null;
    }
    if (typeof rawRetry === 'number') {
      if (!isNonNegativeInt(rawRetry) || rawRetry > 10) {
        throw new Error(label + '.retry must be an integer between 0 and 10');
      }
      if (rawRetry === 0) {
        return null;
      }
      return Object.freeze({
        times: rawRetry,
        delayMs: 200,
        backoff: 'fixed',
        maxDelayMs: 10000
      });
    }
    if (!isPlainObject(rawRetry)) {
      throw new Error(label + '.retry must be a number or an options object');
    }
    if (!isNonNegativeInt(rawRetry.times) || rawRetry.times > 10) {
      throw new Error(label + '.retry.times must be an integer between 0 and 10');
    }
    var delayMs = rawRetry.delayMs === undefined || rawRetry.delayMs === null ? 200 : rawRetry.delayMs;
    if (!isNonNegativeInt(delayMs) || delayMs > 30000) {
      throw new Error(label + '.retry.delayMs must be an integer between 0 and 30000');
    }
    var backoff = rawRetry.backoff === undefined || rawRetry.backoff === null ? 'fixed' : rawRetry.backoff;
    if (backoff !== 'fixed' && backoff !== 'exponential') {
      throw new Error(label + '.retry.backoff must be "fixed" or "exponential"');
    }
    var maxDelayMs = rawRetry.maxDelayMs === undefined || rawRetry.maxDelayMs === null ? 10000 : rawRetry.maxDelayMs;
    if (!isNonNegativeInt(maxDelayMs) || maxDelayMs > 30000) {
      throw new Error(label + '.retry.maxDelayMs must be an integer between 0 and 30000');
    }
    if (rawRetry.times === 0) {
      return null;
    }
    return Object.freeze({
      times: rawRetry.times,
      delayMs: delayMs,
      backoff: backoff,
      maxDelayMs: maxDelayMs
    });
  }

  function computeRetryDelay(retryCfg, attempt) {
    if (!retryCfg || retryCfg.delayMs <= 0) {
      return 0;
    }
    var delay = retryCfg.backoff === 'exponential'
      ? retryCfg.delayMs * Math.pow(2, attempt - 1)
      : retryCfg.delayMs;
    if (delay > retryCfg.maxDelayMs) {
      delay = retryCfg.maxDelayMs;
    }
    return Math.floor(delay);
  }

  var pendingFetches = {};
  var pendingFetchCount = 0;

  function isThenable(val) {
    return val !== null && (typeof val === 'object' || typeof val === 'function') && typeof val.then === 'function';
  }

  function createNamedError(name, message) {
    var err = new Error(message || name);
    err.name = name || 'Error';
    return err;
  }

  function cloneArrayBuffer(ab) {
    if (!ab || typeof ArrayBuffer === 'undefined') {
      return new ArrayBuffer(0);
    }
    var srcView = new Uint8Array(ab);
    var copyView = new Uint8Array(srcView.length);
    copyView.set(srcView);
    return copyView.buffer;
  }

  function toArrayBufferFromBytes(val) {
    if (val === undefined || val === null) {
      return new ArrayBuffer(0);
    }
    if (typeof ArrayBuffer !== 'undefined' && val instanceof ArrayBuffer) {
      return cloneArrayBuffer(val);
    }
    if (typeof ArrayBuffer !== 'undefined' && ArrayBuffer.isView && ArrayBuffer.isView(val)) {
      var u8 = new Uint8Array(val.buffer, val.byteOffset, val.byteLength);
      var copy = new Uint8Array(u8.length);
      copy.set(u8);
      return copy.buffer;
    }
    if (textToBufferHostFn) {
      return textToBufferHostFn(String(val));
    }
    return new ArrayBuffer(0);
  }

  function makeArrayIterator(items) {
    var idx = 0;
    var iter = {
      next: function () {
        if (idx < items.length) {
          return { value: items[idx++], done: false };
        }
        return { value: undefined, done: true };
      }
    };
    if (typeof Symbol === 'function' && Symbol.iterator) {
      iter[Symbol.iterator] = function () { return iter; };
    }
    return iter;
  }

  function Headers(init) {
    this._map = {};
    if (init instanceof Headers) {
      var pairs = init._toPairs();
      for (var i = 0; i < pairs.length; i++) {
        this.append(pairs[i][0], pairs[i][1]);
      }
    } else if (Array.isArray(init)) {
      for (var j = 0; j < init.length; j++) {
        var pair = init[j];
        if (!Array.isArray(pair) || pair.length !== 2) {
          throw new TypeError('Headers array initializer must contain [name, value] pairs');
        }
        this.append(pair[0], pair[1]);
      }
    } else if (init && typeof init === 'object') {
      var ks = Object.keys(init);
      for (var k = 0; k < ks.length; k++) {
        this.append(ks[k], init[ks[k]]);
      }
    }
  }

  Headers.prototype._normalizeKey = function (name) {
    var key = String(name).trim().toLowerCase();
    if (!key) {
      throw new TypeError('Header name must not be empty');
    }
    return key;
  };

  Headers.prototype.append = function (name, value) {
    var key = this._normalizeKey(name);
    var valStr = String(value);
    if (Object.prototype.hasOwnProperty.call(this._map, key)) {
      this._map[key] = this._map[key] + ', ' + valStr;
    } else {
      this._map[key] = valStr;
    }
  };

  Headers.prototype.set = function (name, value) {
    var key = this._normalizeKey(name);
    this._map[key] = String(value);
  };

  Headers.prototype.get = function (name) {
    var key = this._normalizeKey(name);
    return Object.prototype.hasOwnProperty.call(this._map, key) ? this._map[key] : null;
  };

  Headers.prototype.has = function (name) {
    var key = this._normalizeKey(name);
    return Object.prototype.hasOwnProperty.call(this._map, key);
  };

  Headers.prototype['delete'] = function (name) {
    var key = this._normalizeKey(name);
    delete this._map[key];
  };

  Headers.prototype._toPairs = function () {
    var ks = Object.keys(this._map).sort();
    var out = [];
    for (var i = 0; i < ks.length; i++) {
      out.push([ks[i], this._map[ks[i]]]);
    }
    return out;
  };

  Headers.prototype.entries = function () {
    return makeArrayIterator(this._toPairs());
  };

  Headers.prototype.keys = function () {
    return makeArrayIterator(Object.keys(this._map).sort());
  };

  Headers.prototype.values = function () {
    var ks = Object.keys(this._map).sort();
    var out = [];
    for (var i = 0; i < ks.length; i++) {
      out.push(this._map[ks[i]]);
    }
    return makeArrayIterator(out);
  };

  Headers.prototype.forEach = function (cb, thisArg) {
    if (typeof cb !== 'function') {
      throw new TypeError('Headers.forEach requires a callback function');
    }
    var pairs = this._toPairs();
    for (var i = 0; i < pairs.length; i++) {
      cb.call(thisArg, pairs[i][1], pairs[i][0], this);
    }
  };

  if (typeof Symbol === 'function' && Symbol.iterator) {
    Headers.prototype[Symbol.iterator] = Headers.prototype.entries;
  }

  function decodeFormComponent(s) {
    var replaced = String(s).replace(/\+/g, ' ');
    try {
      return decodeURIComponent(replaced);
    } catch (e) {
      return replaced;
    }
  }

  function encodeFormComponent(s) {
    return encodeURIComponent(String(s)).replace(/%20/g, '+');
  }

  function URLSearchParams(init) {
    this._pairs = [];
    if (init === undefined || init === null) {
      return;
    }
    if (init instanceof URLSearchParams) {
      for (var i = 0; i < init._pairs.length; i++) {
        this._pairs.push([init._pairs[i][0], init._pairs[i][1]]);
      }
    } else if (typeof init === 'string') {
      var query = init.charAt(0) === '?' ? init.slice(1) : init;
      if (query) {
        var parts = query.split('&');
        for (var j = 0; j < parts.length; j++) {
          var part = parts[j];
          if (!part) continue;
          var eqIdx = part.indexOf('=');
          if (eqIdx === -1) {
            this._pairs.push([decodeFormComponent(part), '']);
          } else {
            this._pairs.push([
              decodeFormComponent(part.slice(0, eqIdx)),
              decodeFormComponent(part.slice(eqIdx + 1))
            ]);
          }
        }
      }
    } else if (Array.isArray(init)) {
      for (var k = 0; k < init.length; k++) {
        var item = init[k];
        if (!Array.isArray(item) || item.length !== 2) {
          throw new TypeError('URLSearchParams array initializer must contain [name, value] pairs');
        }
        this._pairs.push([String(item[0]), String(item[1])]);
      }
    } else if (typeof init === 'object') {
      var ks = Object.keys(init);
      for (var m = 0; m < ks.length; m++) {
        this._pairs.push([ks[m], String(init[ks[m]])]);
      }
    }
  }

  Object.defineProperty(URLSearchParams.prototype, 'size', {
    get: function () { return this._pairs.length; },
    enumerable: true,
    configurable: true
  });

  URLSearchParams.prototype.append = function (name, value) {
    this._pairs.push([String(name), String(value)]);
  };

  URLSearchParams.prototype['delete'] = function (name, value) {
    var key = String(name);
    var hasVal = arguments.length > 1 && value !== undefined;
    var valStr = hasVal ? String(value) : null;
    var next = [];
    for (var i = 0; i < this._pairs.length; i++) {
      if (this._pairs[i][0] === key && (!hasVal || this._pairs[i][1] === valStr)) {
        continue;
      }
      next.push(this._pairs[i]);
    }
    this._pairs = next;
  };

  URLSearchParams.prototype.get = function (name) {
    var key = String(name);
    for (var i = 0; i < this._pairs.length; i++) {
      if (this._pairs[i][0] === key) {
        return this._pairs[i][1];
      }
    }
    return null;
  };

  URLSearchParams.prototype.getAll = function (name) {
    var key = String(name);
    var out = [];
    for (var i = 0; i < this._pairs.length; i++) {
      if (this._pairs[i][0] === key) {
        out.push(this._pairs[i][1]);
      }
    }
    return out;
  };

  URLSearchParams.prototype.has = function (name, value) {
    var key = String(name);
    var hasVal = arguments.length > 1 && value !== undefined;
    var valStr = hasVal ? String(value) : null;
    for (var i = 0; i < this._pairs.length; i++) {
      if (this._pairs[i][0] === key && (!hasVal || this._pairs[i][1] === valStr)) {
        return true;
      }
    }
    return false;
  };

  URLSearchParams.prototype.set = function (name, value) {
    var key = String(name);
    var valStr = String(value);
    var setDone = false;
    var next = [];
    for (var i = 0; i < this._pairs.length; i++) {
      if (this._pairs[i][0] === key) {
        if (!setDone) {
          next.push([key, valStr]);
          setDone = true;
        }
      } else {
        next.push(this._pairs[i]);
      }
    }
    if (!setDone) {
      next.push([key, valStr]);
    }
    this._pairs = next;
  };

  URLSearchParams.prototype.sort = function () {
    this._pairs.sort(function (a, b) {
      if (a[0] < b[0]) return -1;
      if (a[0] > b[0]) return 1;
      return 0;
    });
  };

  URLSearchParams.prototype.toString = function () {
    var out = [];
    for (var i = 0; i < this._pairs.length; i++) {
      out.push(encodeFormComponent(this._pairs[i][0]) + '=' + encodeFormComponent(this._pairs[i][1]));
    }
    return out.join('&');
  };

  URLSearchParams.prototype.entries = function () {
    var copy = [];
    for (var i = 0; i < this._pairs.length; i++) {
      copy.push([this._pairs[i][0], this._pairs[i][1]]);
    }
    return makeArrayIterator(copy);
  };

  URLSearchParams.prototype.keys = function () {
    var out = [];
    for (var i = 0; i < this._pairs.length; i++) {
      out.push(this._pairs[i][0]);
    }
    return makeArrayIterator(out);
  };

  URLSearchParams.prototype.values = function () {
    var out = [];
    for (var i = 0; i < this._pairs.length; i++) {
      out.push(this._pairs[i][1]);
    }
    return makeArrayIterator(out);
  };

  URLSearchParams.prototype.forEach = function (cb, thisArg) {
    if (typeof cb !== 'function') {
      throw new TypeError('URLSearchParams.forEach requires a callback function');
    }
    for (var i = 0; i < this._pairs.length; i++) {
      cb.call(thisArg, this._pairs[i][1], this._pairs[i][0], this);
    }
  };

  if (typeof Symbol === 'function' && Symbol.iterator) {
    URLSearchParams.prototype[Symbol.iterator] = URLSearchParams.prototype.entries;
  }

  function AbortSignal() {
    this.aborted = false;
    this.reason = undefined;
    this._listeners = [];
    this._timeoutMs = null;
    this._createdAt = Date.now();
  }

  AbortSignal.prototype.throwIfAborted = function () {
    if (this.aborted) {
      throw this.reason;
    }
  };

  AbortSignal.prototype._addAbortListener = function (fn) {
    if (typeof fn === 'function') {
      this._listeners.push(fn);
    }
  };

  AbortSignal.prototype._removeAbortListener = function (fn) {
    var next = [];
    for (var i = 0; i < this._listeners.length; i++) {
      if (this._listeners[i] !== fn) {
        next.push(this._listeners[i]);
      }
    }
    this._listeners = next;
  };

  AbortSignal.abort = function (reason) {
    var sig = new AbortSignal();
    sig.aborted = true;
    sig.reason = reason !== undefined ? reason : createNamedError('AbortError', 'The operation was aborted');
    return sig;
  };

  AbortSignal.timeout = function (milliseconds) {
    var ms = Number(milliseconds);
    if (!isFinite(ms) || ms < 0) {
      throw new TypeError('AbortSignal.timeout requires a non-negative number');
    }
    var sig = new AbortSignal();
    sig._timeoutMs = Math.floor(ms);
    sig._createdAt = Date.now();
    return sig;
  };

  function AbortController() {
    this.signal = new AbortSignal();
  }

  AbortController.prototype.abort = function (reason) {
    if (this.signal.aborted) {
      return;
    }
    this.signal.aborted = true;
    this.signal.reason = reason !== undefined ? reason : createNamedError('AbortError', 'The operation was aborted');
    var listeners = this.signal._listeners.slice();
    this.signal._listeners = [];
    for (var i = 0; i < listeners.length; i++) {
      try {
        listeners[i]();
      } catch (e) {}
    }
  };

  function FetchResponse(raw, init) {
    if (raw && raw.__flowloomInternal) {
      this.status = raw.status;
      this.statusText = raw.statusText || '';
      this.ok = raw.status >= 200 && raw.status < 300;
      this.url = raw.url || '';
      this.redirected = Boolean(raw.redirected);
      this.type = 'basic';
      this.headers = new Headers(raw.headers || []);
      this._body = raw.body || new ArrayBuffer(0);
      this.bodyUsed = false;
      return;
    }
    var opts = init && typeof init === 'object' ? init : {};
    var status = opts.status !== undefined ? Number(opts.status) : 200;
    this.status = status;
    this.statusText = opts.statusText !== undefined ? String(opts.statusText) : '';
    this.ok = status >= 200 && status < 300;
    this.url = '';
    this.redirected = false;
    this.type = 'default';
    this.headers = new Headers(opts.headers);
    this._body = toArrayBufferFromBytes(raw);
    this.bodyUsed = false;
  }

  FetchResponse.prototype._consumeBody = function () {
    if (this.bodyUsed) {
      return Promise.reject(new TypeError('Response body has already been used'));
    }
    this.bodyUsed = true;
    return null;
  };

  FetchResponse.prototype.arrayBuffer = function () {
    var errPromise = this._consumeBody();
    if (errPromise) return errPromise;
    return Promise.resolve(cloneArrayBuffer(this._body));
  };

  FetchResponse.prototype.bytes = function () {
    var errPromise = this._consumeBody();
    if (errPromise) return errPromise;
    return Promise.resolve(new Uint8Array(cloneArrayBuffer(this._body)));
  };

  FetchResponse.prototype.text = function () {
    var errPromise = this._consumeBody();
    if (errPromise) return errPromise;
    var text = bufferToTextHostFn ? bufferToTextHostFn(this._body) : '';
    return Promise.resolve(text);
  };

  FetchResponse.prototype.json = function () {
    var errPromise = this._consumeBody();
    if (errPromise) return errPromise;
    var text = bufferToTextHostFn ? bufferToTextHostFn(this._body) : '';
    try {
      return Promise.resolve(JSON.parse(text));
    } catch (parseErr) {
      return Promise.reject(parseErr);
    }
  };

  FetchResponse.prototype.clone = function () {
    if (this.bodyUsed) {
      throw new TypeError('Cannot clone a Response whose body is already used');
    }
    return new FetchResponse({
      __flowloomInternal: true,
      status: this.status,
      statusText: this.statusText,
      url: this.url,
      redirected: this.redirected,
      headers: this.headers._toPairs(),
      body: cloneArrayBuffer(this._body)
    });
  };

  function FetchRequest(input, init) {
    var base = input instanceof FetchRequest ? input : null;
    var opts = init && typeof init === 'object' ? init : {};
    this.url = base
      ? base.url
      : (typeof input === 'string' ? input : (input && input.href ? String(input.href) : String(input)));
    this.method = opts.method !== undefined ? String(opts.method) : (base ? base.method : 'GET');
    this.headers = new Headers(opts.headers !== undefined ? opts.headers : (base ? base.headers : undefined));
    this.redirect = opts.redirect !== undefined ? String(opts.redirect) : (base ? base.redirect : 'follow');
    this.signal = opts.signal !== undefined ? opts.signal : (base ? base.signal : null);
    this.timeoutMs = opts.timeoutMs !== undefined ? opts.timeoutMs : (base ? base.timeoutMs : undefined);
    this.insecure = opts.insecure !== undefined ? Boolean(opts.insecure) : (base ? base.insecure : false);
    this.bodyUsed = false;

    var rawBody = opts.body !== undefined ? opts.body : (base ? base._rawBody : undefined);
    if (rawBody instanceof URLSearchParams) {
      if (!this.headers.has('content-type')) {
        this.headers.set('Content-Type', 'application/x-www-form-urlencoded;charset=UTF-8');
      }
      this._rawBody = rawBody.toString();
    } else if (rawBody !== undefined && rawBody !== null) {
      if (typeof rawBody === 'string' ||
          (typeof ArrayBuffer !== 'undefined' && rawBody instanceof ArrayBuffer) ||
          (typeof ArrayBuffer !== 'undefined' && ArrayBuffer.isView && ArrayBuffer.isView(rawBody))) {
        this._rawBody = rawBody;
      } else {
        this._rawBody = String(rawBody);
      }
    } else {
      this._rawBody = null;
    }
  }

  FetchRequest.prototype.arrayBuffer = function () {
    if (this.bodyUsed) return Promise.reject(new TypeError('Request body has already been used'));
    this.bodyUsed = true;
    return Promise.resolve(toArrayBufferFromBytes(this._rawBody));
  };

  FetchRequest.prototype.bytes = function () {
    if (this.bodyUsed) return Promise.reject(new TypeError('Request body has already been used'));
    this.bodyUsed = true;
    return Promise.resolve(new Uint8Array(toArrayBufferFromBytes(this._rawBody)));
  };

  FetchRequest.prototype.text = function () {
    if (this.bodyUsed) return Promise.reject(new TypeError('Request body has already been used'));
    this.bodyUsed = true;
    if (this._rawBody === null || this._rawBody === undefined) return Promise.resolve('');
    if (typeof this._rawBody === 'string') return Promise.resolve(this._rawBody);
    return Promise.resolve(bufferToTextHostFn ? bufferToTextHostFn(toArrayBufferFromBytes(this._rawBody)) : '');
  };

  FetchRequest.prototype.json = function () {
    return this.text().then(function (txt) {
      return JSON.parse(txt);
    });
  };

  function pumpPendingFetches(waitMs) {
    if (!fetchPollHostFn) {
      return;
    }
    var batch = fetchPollHostFn(waitMs);
    if (!Array.isArray(batch)) {
      return;
    }
    for (var i = 0; i < batch.length; i++) {
      var item = batch[i];
      if (!item) continue;
      var key = String(item.id);
      var entry = pendingFetches[key];
      if (!entry) continue;
      delete pendingFetches[key];
      pendingFetchCount--;
      if (entry.abortCleanup) {
        entry.abortCleanup();
      }
      if (item.ok) {
        entry.resolve(new FetchResponse({
          __flowloomInternal: true,
          status: item.status,
          statusText: item.statusText,
          url: item.url,
          redirected: item.redirected,
          headers: item.headers,
          body: item.body
        }));
      } else if (item.errorName === 'TypeError') {
        entry.reject(new TypeError(item.message || 'Failed to fetch'));
      } else {
        entry.reject(createNamedError(item.errorName || 'Error', item.message || 'Fetch failed'));
      }
    }
  }

  function awaitValue(val, timeoutMs) {
    if (!isThenable(val) || typeof Promise !== 'function') {
      return val;
    }
    var settled = false;
    var rejected = false;
    var resolvedVal;
    var rejectedErr;
    Promise.resolve(val).then(
      function (v) {
        settled = true;
        resolvedVal = v;
      },
      function (e) {
        settled = true;
        rejected = true;
        rejectedErr = e;
      }
    );

    var startedAt = Date.now();
    var idlePasses = 0;
    while (!settled) {
      if (runJobsHostFn) {
        runJobsHostFn();
      }
      if (settled) {
        break;
      }
      if (timeoutMs !== undefined && timeoutMs !== null) {
        var elapsed = Date.now() - startedAt;
        if (elapsed > timeoutMs) {
          throw new Error('Step timed out after ' + elapsed + 'ms (limit ' + timeoutMs + 'ms)');
        }
      }
      if (pendingFetchCount > 0 && fetchPollHostFn) {
        idlePasses = 0;
        var waitSlice = 50;
        if (timeoutMs !== undefined && timeoutMs !== null) {
          var remaining = timeoutMs - (Date.now() - startedAt);
          if (remaining <= 0) {
            throw new Error('Step timed out after ' + (Date.now() - startedAt) + 'ms (limit ' + timeoutMs + 'ms)');
          }
          if (remaining < waitSlice) {
            waitSlice = remaining;
          }
        }
        pumpPendingFetches(waitSlice);
      } else {
        idlePasses++;
        if (!runJobsHostFn || idlePasses > 2) {
          throw new Error('Workflow returned a Promise that never settled');
        }
      }
    }

    if (rejected) {
      throw rejectedErr;
    }
    return resolvedVal;
  }

  function fetchImpl(input, init) {
    var req;
    try {
      req = new FetchRequest(input, init);
    } catch (buildErr) {
      return Promise.reject(buildErr);
    }

    var signal = req.signal;
    if (signal && signal.aborted) {
      return Promise.reject(signal.reason !== undefined
        ? signal.reason
        : createNamedError('AbortError', 'The operation was aborted'));
    }

    var effectiveTimeoutMs = req.timeoutMs;
    if (signal && signal._timeoutMs !== null && signal._timeoutMs !== undefined) {
      var remainingSig = signal._timeoutMs - (Date.now() - signal._createdAt);
      if (remainingSig <= 0) {
        return Promise.reject(createNamedError('TimeoutError', 'The operation was aborted due to timeout'));
      }
      effectiveTimeoutMs = effectiveTimeoutMs !== undefined && effectiveTimeoutMs !== null
        ? Math.min(Number(effectiveTimeoutMs), remainingSig)
        : remainingSig;
    }

    return new Promise(function (resolve, reject) {
      var reqId;
      try {
        reqId = fetchStartHostFn({
          url: req.url,
          method: req.method,
          headers: req.headers._toPairs(),
          body: req._rawBody,
          redirect: req.redirect,
          timeoutMs: effectiveTimeoutMs,
          insecure: req.insecure
        });
      } catch (startErr) {
        reject(startErr);
        return;
      }

      var key = String(reqId);
      var abortCleanup = null;
      if (signal && typeof signal._addAbortListener === 'function') {
        var onAbort = function () {
          var entry = pendingFetches[key];
          if (entry) {
            delete pendingFetches[key];
            pendingFetchCount--;
            if (fetchAbortHostFn) {
              try { fetchAbortHostFn(reqId); } catch (e) {}
            }
            reject(signal.reason !== undefined
              ? signal.reason
              : createNamedError('AbortError', 'The operation was aborted'));
          }
        };
        signal._addAbortListener(onAbort);
        abortCleanup = function () {
          signal._removeAbortListener(onAbort);
        };
      }

      pendingFetches[key] = {
        resolve: resolve,
        reject: reject,
        abortCleanup: abortCleanup
      };
      pendingFetchCount++;
    });
  }

  function sleepMs(ms) {
    if (typeof ms !== 'number' || !isFinite(ms) || ms < 0) {
      throw new Error('ctx.sleep(ms) requires a non-negative number');
    }
    var rounded = Math.floor(ms);
    if (rounded <= 0) {
      return;
    }
    if (sleepHostFn) {
      sleepHostFn(rounded);
    }
  }

  function safeStepBegin(index, name, attempt) {
    if (stepBeginFn) {
      try {
        stepBeginFn(index, name, attempt);
      } catch (e) {}
    }
  }

  function safeStepEnd(index, name, status, attempts, output, errorMessage) {
    if (stepEndFn) {
      try {
        stepEndFn(index, name, status, attempts, output === undefined ? null : output, errorMessage || null);
      } catch (e) {}
    }
  }

  function resolveDagPrev(stepDef, stepOutputs) {
    var deps = stepDef.dependsOn;
    if (!deps || deps.length === 0) {
      return undefined;
    }
    if (deps.length === 1) {
      return stepOutputs[deps[0]];
    }
    var prevObj = {};
    for (var i = 0; i < deps.length; i++) {
      prevObj[deps[i]] = stepOutputs[deps[i]];
    }
    return prevObj;
  }

  function executeSingleStep(stepIndex, stepDef, ctx, prevVal) {
    if (typeof stepDef.when === 'function') {
      var shouldRun = false;
      try {
        shouldRun = Boolean(awaitValue(stepDef.when(ctx, prevVal)));
      } catch (whenErr) {
        if (isControlSentinel(whenErr)) {
          throw whenErr;
        }
        var whenErrMsg = whenErr && whenErr.message ? String(whenErr.message) : String(whenErr);
        safeStepEnd(stepIndex, stepDef.name, 'FAILED', 1, null, 'when() error: ' + whenErrMsg);
        if (stepDef.continueOnError) {
          consoleObj.warn('Step [' + stepDef.name + '] when() ignored error:', whenErrMsg);
          return {
            status: 'FAILED',
            output: { skippedError: whenErrMsg },
            attempts: 1,
            errorMessage: 'when() error: ' + whenErrMsg,
            continueOnError: true
          };
        }
        return {
          status: 'FAILED',
          output: null,
          attempts: 1,
          errorMessage: 'when() failed: ' + whenErrMsg,
          continueOnError: false
        };
      }
      if (!shouldRun) {
        safeStepEnd(stepIndex, stepDef.name, 'SKIPPED', 0, null, null);
        return {
          status: 'SKIPPED',
          output: undefined,
          attempts: 0,
          errorMessage: null,
          continueOnError: stepDef.continueOnError
        };
      }
    }

    var maxAttempts = 1 + (stepDef.retry ? stepDef.retry.times : 0);
    var attempt = 0;
    var lastErrMsg = null;

    while (attempt < maxAttempts) {
      attempt++;
      safeStepBegin(stepIndex, stepDef.name, attempt);
      var attemptStart = Date.now();
      try {
        var rawStepOut = stepDef.run(ctx, prevVal);
        var remainingStepMs = null;
        if (stepDef.timeoutMs) {
          remainingStepMs = stepDef.timeoutMs - (Date.now() - attemptStart);
          if (remainingStepMs <= 0 && isThenable(rawStepOut)) {
            throw new Error('Step timed out after ' + (Date.now() - attemptStart) + 'ms (limit ' + stepDef.timeoutMs + 'ms)');
          }
        }
        var stepOut = awaitValue(rawStepOut, remainingStepMs);
        if (stepDef.timeoutMs && (Date.now() - attemptStart) > stepDef.timeoutMs) {
          throw new Error('Step timed out after ' + (Date.now() - attemptStart) + 'ms (limit ' + stepDef.timeoutMs + 'ms)');
        }
        safeStepEnd(stepIndex, stepDef.name, 'SUCCEEDED', attempt, stepOut, null);
        return {
          status: 'SUCCEEDED',
          output: stepOut,
          attempts: attempt,
          errorMessage: null,
          continueOnError: stepDef.continueOnError
        };
      } catch (err) {
        if (isControlSentinel(err)) {
          safeStepEnd(
            stepIndex,
            stepDef.name,
            err === CANCEL_SENTINEL ? 'CANCELLED' : 'FAILED',
            attempt,
            null,
            err === CANCEL_SENTINEL ? 'Step was cancelled' : 'Workflow execution timed out'
          );
          throw err;
        }
        lastErrMsg = err && err.message ? String(err.message) : String(err);
        if (attempt < maxAttempts) {
          var delay = computeRetryDelay(stepDef.retry, attempt);
          consoleObj.warn(
            'Step [' + stepDef.name + '] attempt ' + attempt + '/' + maxAttempts + ' failed: ' + lastErrMsg +
            (delay > 0 ? '; retrying in ' + delay + 'ms' : '; retrying immediately')
          );
          if (delay > 0) {
            sleepMs(delay);
          }
        }
      }
    }

    safeStepEnd(stepIndex, stepDef.name, 'FAILED', attempt, null, lastErrMsg);
    if (stepDef.continueOnError) {
      consoleObj.warn('Step [' + stepDef.name + '] ignored error:', lastErrMsg);
      return {
        status: 'FAILED',
        output: { skippedError: lastErrMsg },
        attempts: attempt,
        errorMessage: lastErrMsg,
        continueOnError: true
      };
    }
    return {
      status: 'FAILED',
      output: null,
      attempts: attempt,
      errorMessage: lastErrMsg,
      continueOnError: false
    };
  }

  function resolveDagReturnValue(normalizedSteps, dependents, stepOutputs) {
    var sinkNames = [];
    for (var i = 0; i < normalizedSteps.length; i++) {
      if (!dependents[i] || dependents[i].length === 0) {
        sinkNames.push(normalizedSteps[i].name);
      }
    }
    if (sinkNames.length === 1) {
      return stepOutputs[sinkNames[0]];
    }
    var summary = {};
    for (var j = 0; j < sinkNames.length; j++) {
      summary[sinkNames[j]] = stepOutputs[sinkNames[j]];
    }
    return summary;
  }

  var triggerApi = Object.freeze({
    manual: function () {
      return Object.freeze({ type: 'MANUAL' });
    },
    interval: function (everyMs, initialDelayMs) {
      if (typeof everyMs !== 'number' || !isFinite(everyMs) || everyMs <= 0) {
        throw new Error('trigger.interval(everyMs) requires a positive number');
      }
      var delay = initialDelayMs === undefined ? 0 : initialDelayMs;
      if (typeof delay !== 'number' || !isFinite(delay) || delay < 0) {
        throw new Error('trigger.interval initialDelayMs must be non-negative');
      }
      return Object.freeze({
        type: 'INTERVAL',
        everyMs: Math.floor(everyMs),
        initialDelayMs: Math.floor(delay)
      });
    },
    cron: function (expression, zoneId) {
      if (typeof expression !== 'string' || !expression.trim()) {
        throw new Error('trigger.cron(expression) requires a non-empty cron string');
      }
      if (zoneId !== undefined && zoneId !== null && typeof zoneId !== 'string') {
        throw new Error('trigger.cron zoneId must be a string');
      }
      return Object.freeze({
        type: 'CRON',
        cronExpression: expression.trim(),
        zoneId: typeof zoneId === 'string' && zoneId.trim() ? zoneId.trim() : null
      });
    },
    event: function (eventType) {
      if (typeof eventType !== 'string' || !eventType.trim()) {
        throw new Error('trigger.event(eventType) requires a non-empty event type');
      }
      return Object.freeze({
        type: 'EVENT',
        eventType: eventType.trim()
      });
    }
  });

  function step(name, handler, options) {
    if (typeof name !== 'string' || !name.trim()) {
      throw new Error('step(name, handler) requires a non-empty step name');
    }
    var trimmedName = name.trim();
    if (typeof handler !== 'function') {
      throw new Error('step("' + trimmedName + '") requires a handler function');
    }
    var opts = options === undefined ? {} : options;
    if (!isPlainObject(opts)) {
      throw new Error('step("' + trimmedName + '") options must be an object');
    }
    if (opts.when !== undefined && typeof opts.when !== 'function') {
      throw new Error('step("' + trimmedName + '").when must be a function');
    }
    if (opts.continueOnError !== undefined && typeof opts.continueOnError !== 'boolean') {
      throw new Error('step("' + trimmedName + '").continueOnError must be a boolean');
    }
    if (opts.timeoutMs !== undefined && opts.timeoutMs !== null && !isPositiveInt(opts.timeoutMs)) {
      throw new Error('step("' + trimmedName + '").timeoutMs must be a positive integer');
    }
    var retryCfg = normalizeRetry(opts.retry, 'step("' + trimmedName + '")');
    var depInfo = normalizeDependsOn(opts.dependsOn, 'step("' + trimmedName + '")');

    return Object.freeze({
      __flowloomStep: true,
      name: trimmedName,
      run: handler,
      when: opts.when,
      continueOnError: Boolean(opts.continueOnError),
      retry: retryCfg,
      timeoutMs: opts.timeoutMs != null ? opts.timeoutMs : null,
      dependsOn: Object.freeze(depInfo.list),
      __hasExplicitDependsOn: depInfo.explicit
    });
  }

  function normalizeTrigger(rawTrigger) {
    if (rawTrigger === undefined) {
      return null;
    }
    if (!isPlainObject(rawTrigger) || typeof rawTrigger.type !== 'string') {
      throw new Error('workflow.trigger must be created via trigger.* or contain a valid type');
    }
    var type = rawTrigger.type.trim().toUpperCase();
    if (type === 'MANUAL') {
      return { type: 'MANUAL' };
    }
    if (type === 'INTERVAL') {
      if (!isPositiveInt(rawTrigger.everyMs)) {
        throw new Error('trigger.everyMs must be a positive integer');
      }
      var delay = rawTrigger.initialDelayMs === undefined || rawTrigger.initialDelayMs === null ? 0 : rawTrigger.initialDelayMs;
      if (!isNonNegativeInt(delay)) {
        throw new Error('trigger.initialDelayMs must be a non-negative integer');
      }
      return { type: 'INTERVAL', everyMs: rawTrigger.everyMs, initialDelayMs: delay };
    }
    if (type === 'CRON') {
      if (typeof rawTrigger.cronExpression !== 'string' || !rawTrigger.cronExpression.trim()) {
        throw new Error('trigger.cronExpression must be a non-empty string');
      }
      return {
        type: 'CRON',
        cronExpression: rawTrigger.cronExpression.trim(),
        zoneId: typeof rawTrigger.zoneId === 'string' && rawTrigger.zoneId.trim() ? rawTrigger.zoneId.trim() : null
      };
    }
    if (type === 'EVENT') {
      if (typeof rawTrigger.eventType !== 'string' || !rawTrigger.eventType.trim()) {
        throw new Error('trigger.eventType must be a non-empty string');
      }
      return { type: 'EVENT', eventType: rawTrigger.eventType.trim() };
    }
    throw new Error('Unsupported trigger.type: ' + rawTrigger.type);
  }

  function invokeOnError(onErrorFn, errMsg, stepName, attempts, ctx) {
    if (typeof onErrorFn !== 'function') {
      return;
    }
    try {
      var hookResult = onErrorFn({
        message: errMsg,
        step: stepName || null,
        attempts: attempts || 1
      }, ctx);
      if (isThenable(hookResult)) {
        awaitValue(hookResult);
      }
    } catch (hookErr) {
      var hookMsg = hookErr && hookErr.message ? String(hookErr.message) : String(hookErr);
      consoleObj.warn('workflow.onError hook threw error:', hookMsg);
    }
  }

  var workflowDefined = false;

  function defineWorkflow(spec) {
    if (workflowDefined) {
      throw new Error('defineWorkflow() can only be called once per workflow script');
    }
    workflowDefined = true;

    if (!isPlainObject(spec)) {
      throw new Error('defineWorkflow(spec) requires a configuration object');
    }

    if (spec.id !== undefined && spec.id !== null && typeof spec.id !== 'string') {
      throw new Error('workflow.id must be a string');
    }
    if (spec.name !== undefined) {
      if (typeof spec.name !== 'string' || !spec.name.trim()) {
        throw new Error('workflow.name must be a non-empty string');
      }
    }
    if (spec.agentId !== undefined && spec.agentId !== null && typeof spec.agentId !== 'string') {
      throw new Error('workflow.agentId must be a string');
    }
    var normalizedAgentTags = normalizeAgentTags(spec.agentTags);
    if (spec.overlap !== undefined && spec.overlap !== null && spec.overlap !== 'SKIP' && spec.overlap !== 'ALLOW_PARALLEL') {
      throw new Error('workflow.overlap must be "SKIP" or "ALLOW_PARALLEL"');
    }
    if (spec.maxConcurrentRuns !== undefined && spec.maxConcurrentRuns !== null && !isPositiveInt(spec.maxConcurrentRuns)) {
      throw new Error('workflow.maxConcurrentRuns must be a positive integer');
    }
    if (spec.enabled !== undefined && spec.enabled !== null && typeof spec.enabled !== 'boolean') {
      throw new Error('workflow.enabled must be a boolean');
    }
    if (spec.timeoutMs !== undefined && spec.timeoutMs !== null && !isPositiveInt(spec.timeoutMs)) {
      throw new Error('workflow.timeoutMs must be a positive integer');
    }
    if (spec.maxInstructions !== undefined && spec.maxInstructions !== null && !isPositiveInt(spec.maxInstructions)) {
      throw new Error('workflow.maxInstructions must be a positive integer');
    }
    if (spec.bindings !== undefined && spec.bindings !== null && !isPlainObject(spec.bindings)) {
      throw new Error('workflow.bindings must be a plain object');
    }
    if (spec.onError !== undefined && spec.onError !== null && typeof spec.onError !== 'function') {
      throw new Error('workflow.onError must be a function');
    }

    var hasRun = typeof spec.run === 'function';
    var hasSteps = Array.isArray(spec.steps);
    if (spec.run !== undefined && !hasRun) {
      throw new Error('workflow.run must be a function');
    }
    if (spec.steps !== undefined && !hasSteps) {
      throw new Error('workflow.steps must be an array of step(...)');
    }
    if (!hasRun && (!hasSteps || spec.steps.length === 0)) {
      throw new Error('defineWorkflow() requires either a run(ctx) function or a non-empty steps array');
    }
    if (hasRun && hasSteps && spec.steps.length > 0) {
      throw new Error('defineWorkflow() cannot specify both run(ctx) and steps');
    }

    var normalizedSteps = [];
    var stepNames = [];
    var stepGraph = [];
    var dagMode = false;
    if (hasSteps) {
      for (var i = 0; i < spec.steps.length; i++) {
        var st = spec.steps[i];
        if (!isPlainObject(st) || typeof st.name !== 'string' || !st.name.trim() || typeof st.run !== 'function') {
          throw new Error('Each item in workflow.steps must be created via step(name, handler)');
        }
        if (st.when !== undefined && typeof st.when !== 'function') {
          throw new Error('Step "' + st.name + '".when must be a function');
        }
        var trimmedName = st.name.trim();
        var stepRetry = normalizeRetry(st.retry, 'Step "' + trimmedName + '"');
        if (st.timeoutMs !== undefined && st.timeoutMs !== null && !isPositiveInt(st.timeoutMs)) {
          throw new Error('Step "' + trimmedName + '".timeoutMs must be a positive integer');
        }
        var stepDepInfo;
        if (st.__flowloomStep && Array.isArray(st.dependsOn)) {
          stepDepInfo = {
            explicit: Boolean(st.__hasExplicitDependsOn) || st.dependsOn.length > 0,
            list: st.dependsOn.slice()
          };
        } else {
          stepDepInfo = normalizeDependsOn(st.dependsOn, 'Step "' + trimmedName + '"');
        }
        if (stepDepInfo.explicit) {
          dagMode = true;
        }
        normalizedSteps.push({
          name: trimmedName,
          run: st.run,
          when: st.when,
          continueOnError: Boolean(st.continueOnError),
          retry: stepRetry,
          timeoutMs: st.timeoutMs != null ? st.timeoutMs : null,
          dependsOn: stepDepInfo.list
        });
        stepNames.push(trimmedName);
        stepGraph.push({
          name: trimmedName,
          dependsOn: stepDepInfo.list.slice()
        });
      }
    }

    var dagMeta = null;
    if (dagMode) {
      dagMeta = validateDagAndTopoSort(normalizedSteps);
    }

    var normalizedTrigger = normalizeTrigger(spec.trigger);
    var defaultBindings = {};
    if (isPlainObject(spec.bindings)) {
      var bKeys = Object.keys(spec.bindings);
      for (var bi = 0; bi < bKeys.length; bi++) {
        var bk = bKeys[bi];
        defaultBindings[bk] = spec.bindings[bk];
      }
    }

    if (mode === 'inspect') {
      if (captureSpec) {
        captureSpec({
          id: typeof spec.id === 'string' && spec.id.trim() ? spec.id.trim() : null,
          name: typeof spec.name === 'string' && spec.name.trim() ? spec.name.trim() : null,
          agentId: typeof spec.agentId === 'string' && spec.agentId.trim() ? spec.agentId.trim() : null,
          agentTags: normalizedAgentTags,
          trigger: normalizedTrigger,
          overlapPolicy: spec.overlap || null,
          maxConcurrentRuns: spec.maxConcurrentRuns != null ? spec.maxConcurrentRuns : null,
          enabled: typeof spec.enabled === 'boolean' ? spec.enabled : null,
          timeoutMs: spec.timeoutMs != null ? spec.timeoutMs : null,
          maxInstructions: spec.maxInstructions != null ? spec.maxInstructions : null,
          defaultBindings: defaultBindings,
          steps: stepNames,
          stepGraph: stepGraph,
          dagMode: dagMode
        });
      }
      return undefined;
    }

    var mergedParams = {};
    var dk = Object.keys(defaultBindings);
    for (var di = 0; di < dk.length; di++) {
      mergedParams[dk[di]] = defaultBindings[dk[di]];
    }
    if (isPlainObject(runtimeParams)) {
      var rk = Object.keys(runtimeParams);
      for (var ri = 0; ri < rk.length; ri++) {
        mergedParams[rk[ri]] = runtimeParams[rk[ri]];
      }
    }

    var stepOutputs = {};
    if (initialStepOutputs) {
      var ik = Object.keys(initialStepOutputs);
      for (var ii = 0; ii < ik.length; ii++) {
        stepOutputs[ik[ii]] = initialStepOutputs[ik[ii]];
      }
    }

    var ctx = {
      runId: execMeta.runId,
      taskId: execMeta.taskId,
      runNumber: typeof execMeta.runNumber === 'number' ? execMeta.runNumber : 0,
      message: execMeta.message || null,
      agentId: execMeta.agentId || null,
      agentTags: Array.isArray(execMeta.agentTags) ? execMeta.agentTags.slice() : [],
      triggerSource: execMeta.triggerSource,
      chainDepth: execMeta.chainDepth,
      event: execMeta.event,
      params: mergedParams,
      env: envObj,
      runtimeEnv: runtimeEnvObj,
      steps: stepOutputs,
      log: consoleObj,
      emit: function (eventType, payload) {
        return emitFn(eventType, payload);
      },
      triggerTask: function (targetTaskId, bindings) {
        return triggerFn(targetTaskId, bindings);
      },
      sleep: function (ms) {
        sleepMs(ms);
      }
    };

    // DAG 并行 Worker 模式：仅执行指定步骤并回传结构化结果
    if (mode === 'dag-worker') {
      if (!hasSteps || targetStepIndex < 0 || targetStepIndex >= normalizedSteps.length) {
        throw new Error('Invalid DAG worker targetStepIndex: ' + targetStepIndex);
      }
      var targetStep = normalizedSteps[targetStepIndex];
      var workerPrev = resolveDagPrev(targetStep, stepOutputs);
      var workerOutcome = executeSingleStep(targetStepIndex, targetStep, ctx, workerPrev);
      if (dagWorkerResultFn) {
        dagWorkerResultFn(workerOutcome);
      }
      return workerOutcome;
    }

    if (hasRun) {
      safeStepBegin(0, 'run', 1);
      try {
        var runResult = awaitValue(spec.run(ctx));
        safeStepEnd(0, 'run', 'SUCCEEDED', 1, runResult, null);
        return runResult;
      } catch (runErr) {
        if (isControlSentinel(runErr)) {
          safeStepEnd(
            0,
            'run',
            runErr === CANCEL_SENTINEL ? 'CANCELLED' : 'FAILED',
            1,
            null,
            runErr === CANCEL_SENTINEL ? 'Execution was cancelled' : 'Workflow execution timed out'
          );
          throw runErr;
        }
        var runErrMsg = runErr && runErr.message ? String(runErr.message) : String(runErr);
        safeStepEnd(0, 'run', 'FAILED', 1, null, runErrMsg);
        invokeOnError(spec.onError, runErrMsg, 'run', 1, ctx);
        throw runErr;
      }
    }

    // DAG 并行编排模式
    if (dagMode) {
      if (runDagHostFn) {
        var dagPlan = [];
        for (var pi = 0; pi < normalizedSteps.length; pi++) {
          dagPlan.push({
            index: pi,
            name: normalizedSteps[pi].name,
            dependsOn: normalizedSteps[pi].dependsOn.slice(),
            continueOnError: normalizedSteps[pi].continueOnError
          });
        }
        var dagResult = runDagHostFn(dagPlan);
        if (dagResult && isPlainObject(dagResult.outputs)) {
          var okKeys = Object.keys(dagResult.outputs);
          for (var oi = 0; oi < okKeys.length; oi++) {
            stepOutputs[okKeys[oi]] = dagResult.outputs[okKeys[oi]];
          }
        }
        if (dagResult && dagResult.failed) {
          var dagErrMsg = dagResult.errorMessage || 'DAG step execution failed';
          var dagFailedStep = dagResult.failedStep || null;
          var dagFailedAttempts = dagResult.failedAttempts || 1;
          invokeOnError(spec.onError, dagErrMsg, dagFailedStep, dagFailedAttempts, ctx);
          throw new Error('Step [' + (dagFailedStep || 'unknown') + '] failed: ' + dagErrMsg);
        }
        return resolveDagReturnValue(normalizedSteps, dagMeta.dependents, stepOutputs);
      }

      // 降级路径：若宿主未注入并行 DAG 执行器，则按确定性拓扑序串行执行
      for (var ti = 0; ti < dagMeta.topoOrder.length; ti++) {
        var topoIdx = dagMeta.topoOrder[ti];
        var topoStep = normalizedSteps[topoIdx];
        var topoPrev = resolveDagPrev(topoStep, stepOutputs);
        var topoOutcome = executeSingleStep(topoIdx, topoStep, ctx, topoPrev);
        if (topoOutcome.status === 'SUCCEEDED') {
          stepOutputs[topoStep.name] = topoOutcome.output;
        } else if (topoOutcome.status === 'FAILED') {
          if (topoOutcome.continueOnError) {
            stepOutputs[topoStep.name] = topoOutcome.output;
          } else {
            invokeOnError(spec.onError, topoOutcome.errorMessage, topoStep.name, topoOutcome.attempts, ctx);
            throw new Error('Step [' + topoStep.name + '] failed: ' + topoOutcome.errorMessage);
          }
        }
      }
      return resolveDagReturnValue(normalizedSteps, dagMeta.dependents, stepOutputs);
    }

    // 传统顺序流水线模式（完全向后兼容）
    var current = undefined;
    for (var si = 0; si < normalizedSteps.length; si++) {
      var stepDef = normalizedSteps[si];
      var seqOutcome = executeSingleStep(si, stepDef, ctx, current);
      if (seqOutcome.status === 'SUCCEEDED') {
        current = seqOutcome.output;
        stepOutputs[stepDef.name] = current;
      } else if (seqOutcome.status === 'FAILED') {
        if (seqOutcome.continueOnError) {
          current = seqOutcome.output;
          stepOutputs[stepDef.name] = current;
        } else {
          invokeOnError(spec.onError, seqOutcome.errorMessage, stepDef.name, seqOutcome.attempts, ctx);
          throw new Error('Step [' + stepDef.name + '] failed: ' + seqOutcome.errorMessage);
        }
      }
    }
    return current;
  }

  if (mode !== 'inspect') {
    Object.defineProperty(global, '__flowloomSettlePromise', { value: awaitValue, enumerable: false, writable: false, configurable: false });
  }
  if (fetchStartHostFn || mode === 'inspect') {
    Object.defineProperty(global, 'Headers', { value: Headers, enumerable: false, writable: false, configurable: false });
    Object.defineProperty(global, 'URLSearchParams', { value: URLSearchParams, enumerable: false, writable: false, configurable: false });
    Object.defineProperty(global, 'AbortSignal', { value: AbortSignal, enumerable: false, writable: false, configurable: false });
    Object.defineProperty(global, 'AbortController', { value: AbortController, enumerable: false, writable: false, configurable: false });
    Object.defineProperty(global, 'Request', { value: FetchRequest, enumerable: false, writable: false, configurable: false });
    Object.defineProperty(global, 'Response', { value: FetchResponse, enumerable: false, writable: false, configurable: false });
    Object.defineProperty(global, 'fetch', {
      value: fetchStartHostFn ? fetchImpl : function () {
        return Promise.reject(new Error('fetch() is disabled during static workflow inspection'));
      },
      enumerable: false,
      writable: false,
      configurable: false
    });
  }
  Object.defineProperty(global, 'trigger', { value: triggerApi, enumerable: false, writable: false, configurable: false });
  Object.defineProperty(global, 'step', { value: step, enumerable: false, writable: false, configurable: false });
  Object.defineProperty(global, 'defineWorkflow', { value: defineWorkflow, enumerable: false, writable: false, configurable: false });
})(typeof globalThis !== 'undefined' ? globalThis : this);
