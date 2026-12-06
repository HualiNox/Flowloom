(function (global) {
  var mode = global.__flowloomDslMode || 'execute';
  var runtimeParams = global.__flowloomParams || {};
  var captureSpec = typeof global.__flowloomCaptureSpec === 'function' ? global.__flowloomCaptureSpec : null;
  var execMeta = global.execution || { runId: '', taskId: '', triggerSource: 'MANUAL', chainDepth: 0, event: null };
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

  function isPlainObject(val) {
    return val !== null && typeof val === 'object' && !Array.isArray(val);
  }

  function isPositiveInt(val) {
    return typeof val === 'number' && isFinite(val) && Math.floor(val) === val && val > 0;
  }

  function isNonNegativeInt(val) {
    return typeof val === 'number' && isFinite(val) && Math.floor(val) === val && val >= 0;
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
    if (typeof handler !== 'function') {
      throw new Error('step("' + name.trim() + '") requires a handler function');
    }
    var opts = options === undefined ? {} : options;
    if (!isPlainObject(opts)) {
      throw new Error('step("' + name.trim() + '") options must be an object');
    }
    if (opts.when !== undefined && typeof opts.when !== 'function') {
      throw new Error('step("' + name.trim() + '").when must be a function');
    }
    if (opts.continueOnError !== undefined && typeof opts.continueOnError !== 'boolean') {
      throw new Error('step("' + name.trim() + '").continueOnError must be a boolean');
    }
    return Object.freeze({
      __flowloomStep: true,
      name: name.trim(),
      run: handler,
      when: opts.when,
      continueOnError: Boolean(opts.continueOnError)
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
        normalizedSteps.push({
          name: trimmedName,
          run: st.run,
          when: st.when,
          continueOnError: Boolean(st.continueOnError)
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
      }
    };

    if (hasRun) {
      return spec.run(ctx);
    }

    var current = undefined;
    for (var si = 0; si < normalizedSteps.length; si++) {
      var stepDef = normalizedSteps[si];
      if (typeof stepDef.when === 'function' && !stepDef.when(ctx, current)) {
        continue;
      }
      try {
        current = stepDef.run(ctx, current);
        stepOutputs[stepDef.name] = current;
      } catch (err) {
        var errMsg = err && err.message ? String(err.message) : String(err);
        if (stepDef.continueOnError) {
          consoleObj.warn('Step [' + stepDef.name + '] ignored error:', errMsg);
          current = { skippedError: errMsg };
          stepOutputs[stepDef.name] = current;
        } else {
          throw new Error('Step [' + stepDef.name + '] failed: ' + errMsg);
        }
      }
    }
    return current;
  }

  Object.defineProperty(global, 'trigger', { value: triggerApi, enumerable: false, writable: false, configurable: false });
  Object.defineProperty(global, 'step', { value: step, enumerable: false, writable: false, configurable: false });
  Object.defineProperty(global, 'defineWorkflow', { value: defineWorkflow, enumerable: false, writable: false, configurable: false });
})(this);
