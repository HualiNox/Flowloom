(function (global) {
  var mode = global.__flowloomDslMode || 'execute';
  var runtimeParams = global.__flowloomParams || {};
  var rawEnv = global.__flowloomEnv && typeof global.__flowloomEnv === 'object' ? global.__flowloomEnv : {};
  var rawRuntimeEnv = global.__flowloomRuntimeEnv && typeof global.__flowloomRuntimeEnv === 'object' ? global.__flowloomRuntimeEnv : {};
  var captureSpec = typeof global.__flowloomCaptureSpec === 'function' ? global.__flowloomCaptureSpec : null;
  var stepBeginFn = typeof global.__flowloomStepBegin === 'function' ? global.__flowloomStepBegin : null;
  var stepEndFn = typeof global.__flowloomStepEnd === 'function' ? global.__flowloomStepEnd : null;
  var sleepHostFn = typeof global.__flowloomSleep === 'function' ? global.__flowloomSleep : null;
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
        shouldRun = Boolean(stepDef.when(ctx, prevVal));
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
        var stepOut = stepDef.run(ctx, prevVal);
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
      onErrorFn({
        message: errMsg,
        step: stepName || null,
        attempts: attempts || 1
      }, ctx);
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
        var runResult = spec.run(ctx);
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

  Object.defineProperty(global, 'trigger', { value: triggerApi, enumerable: false, writable: false, configurable: false });
  Object.defineProperty(global, 'step', { value: step, enumerable: false, writable: false, configurable: false });
  Object.defineProperty(global, 'defineWorkflow', { value: defineWorkflow, enumerable: false, writable: false, configurable: false });
})(typeof globalThis !== 'undefined' ? globalThis : this);
