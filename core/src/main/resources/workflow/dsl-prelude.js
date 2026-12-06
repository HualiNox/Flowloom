(function (global) {
  var mode = global.__flowloomDslMode || 'execute';
  var runtimeParams = global.__flowloomParams || {};
  var captureSpec = typeof global.__flowloomCaptureSpec === 'function' ? global.__flowloomCaptureSpec : null;
  var stepBeginFn = typeof global.__flowloomStepBegin === 'function' ? global.__flowloomStepBegin : null;
  var stepEndFn = typeof global.__flowloomStepEnd === 'function' ? global.__flowloomStepEnd : null;
  var sleepHostFn = typeof global.__flowloomSleep === 'function' ? global.__flowloomSleep : null;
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
  try { delete global.__flowloomCaptureSpec; } catch (e) {}
  try { delete global.__flowloomStepBegin; } catch (e) {}
  try { delete global.__flowloomStepEnd; } catch (e) {}
  try { delete global.__flowloomSleep; } catch (e) {}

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

    return Object.freeze({
      __flowloomStep: true,
      name: trimmedName,
      run: handler,
      when: opts.when,
      continueOnError: Boolean(opts.continueOnError),
      retry: retryCfg,
      timeoutMs: opts.timeoutMs != null ? opts.timeoutMs : null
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
        normalizedSteps.push({
          name: trimmedName,
          run: st.run,
          when: st.when,
          continueOnError: Boolean(st.continueOnError),
          retry: stepRetry,
          timeoutMs: st.timeoutMs != null ? st.timeoutMs : null
        });
        stepNames.push(trimmedName);
      }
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
          steps: stepNames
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

    if (hasRun) {
      safeStepBegin(0, 'run', 1);
      try {
        var runResult = spec.run(ctx);
        safeStepEnd(0, 'run', 'SUCCEEDED', 1, runResult, null);
        return runResult;
      } catch (runErr) {
        var runErrMsg = runErr && runErr.message ? String(runErr.message) : String(runErr);
        safeStepEnd(0, 'run', 'FAILED', 1, null, runErrMsg);
        invokeOnError(spec.onError, runErrMsg, 'run', 1, ctx);
        throw runErr;
      }
    }

    var current = undefined;
    for (var si = 0; si < normalizedSteps.length; si++) {
      var stepDef = normalizedSteps[si];
      if (typeof stepDef.when === 'function') {
        var shouldRun = false;
        try {
          shouldRun = Boolean(stepDef.when(ctx, current));
        } catch (whenErr) {
          var whenErrMsg = whenErr && whenErr.message ? String(whenErr.message) : String(whenErr);
          safeStepEnd(si, stepDef.name, 'FAILED', 1, null, 'when() error: ' + whenErrMsg);
          if (stepDef.continueOnError) {
            consoleObj.warn('Step [' + stepDef.name + '] when() ignored error:', whenErrMsg);
            current = { skippedError: whenErrMsg };
            stepOutputs[stepDef.name] = current;
            continue;
          }
          invokeOnError(spec.onError, whenErrMsg, stepDef.name, 1, ctx);
          throw new Error('Step [' + stepDef.name + '] when() failed: ' + whenErrMsg);
        }
        if (!shouldRun) {
          safeStepEnd(si, stepDef.name, 'SKIPPED', 0, null, null);
          continue;
        }
      }

      var maxAttempts = 1 + (stepDef.retry ? stepDef.retry.times : 0);
      var attempt = 0;
      var succeeded = false;
      var lastErrMsg = null;

      while (attempt < maxAttempts) {
        attempt++;
        safeStepBegin(si, stepDef.name, attempt);
        var attemptStart = Date.now();
        try {
          var stepOut = stepDef.run(ctx, current);
          if (stepDef.timeoutMs && (Date.now() - attemptStart) > stepDef.timeoutMs) {
            throw new Error('Step timed out after ' + (Date.now() - attemptStart) + 'ms (limit ' + stepDef.timeoutMs + 'ms)');
          }
          current = stepOut;
          stepOutputs[stepDef.name] = current;
          safeStepEnd(si, stepDef.name, 'SUCCEEDED', attempt, current, null);
          succeeded = true;
          break;
        } catch (err) {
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

      if (!succeeded) {
        safeStepEnd(si, stepDef.name, 'FAILED', attempt, null, lastErrMsg);
        if (stepDef.continueOnError) {
          consoleObj.warn('Step [' + stepDef.name + '] ignored error:', lastErrMsg);
          current = { skippedError: lastErrMsg };
          stepOutputs[stepDef.name] = current;
        } else {
          invokeOnError(spec.onError, lastErrMsg, stepDef.name, attempt, ctx);
          throw new Error('Step [' + stepDef.name + '] failed: ' + lastErrMsg);
        }
      }
    }
    return current;
  }

  Object.defineProperty(global, 'trigger', { value: triggerApi, enumerable: false, writable: false, configurable: false });
  Object.defineProperty(global, 'step', { value: step, enumerable: false, writable: false, configurable: false });
  Object.defineProperty(global, 'defineWorkflow', { value: defineWorkflow, enumerable: false, writable: false, configurable: false });
})(typeof globalThis !== 'undefined' ? globalThis : this);
