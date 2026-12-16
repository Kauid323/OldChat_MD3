-- Load on the Lua worker after runtime.lua, with the same private host table.
local host = ...
local request, connect = host.request, host.connect
local await_request, encode, decode = await, json.encode, json.decode

-- get/post/download in runtime.lua look up http.request at call time.
function http.request(opts, callback)
  assert(type(opts) == 'table', 'http.request 需要选项表')
  assert(callback == nil or type(callback) == 'function', 'callback 必须是函数')
  local spec = {}
  for k,v in pairs(opts) do spec[k] = v end
  if type(spec.form) ~= 'table' and type(spec.body) == 'table' then
    spec.body, spec.encoded = encode(spec.body), true
  end
  local save_to = spec.save_to
  local function start(done)
    return request(spec, function(resp, err)
      -- JSON is decoded by the host for Content-Type: *json* and opts.json.
      if resp and resp.status < 400 and save_to ~= nil and resp.path ~= save_to then
        local called, ok, message = pcall(fs.write, save_to, resp.body)
        if not called then return done(nil, tostring(ok)) end
        if not ok then return done(nil, message or '保存下载文件失败') end
        resp.body, resp.json, resp.path = '', nil, save_to
      end
      return done(resp, err)
    end)
  end
  if callback then return start(callback) end
  return await_request(start)
end

local event_names = {open=true, message=true, json=true, binary=true, error=true, close=true}
function ws.connect(url, opts)
  if type(url) == 'table' then opts, url = url, url.url end
  opts = opts or {}
  assert(type(url) == 'string' and type(opts) == 'table', 'ws.connect 需要地址和选项表')
  local callbacks = {}
  for name in pairs(event_names) do
    local fn = opts['on_' .. name]
    assert(fn == nil or type(fn) == 'function', 'on_' .. name .. ' 必须是函数')
    callbacks[name] = fn
  end
  local sock = {}
  local function dispatch(kind, ...)
    local name = kind:sub(4)
    local fn = callbacks[name]
    if name == 'close' then
      -- Release every event closure even if the close callback raises an error.
      callbacks = {}
      if fn then return fn(...) end
      return
    end
    if fn then fn(...) end
    if name == 'message' and callbacks.json then
      local obj = decode(...)
      if obj ~= nil then callbacks.json(obj) end
    end
  end
  local conn = connect(url, opts, dispatch)
  function sock:send(value)
    local kind = type(value)
    assert(kind == 'table' or kind == 'string' or kind == 'number' or kind == 'boolean',
      'ws:send 参数必须是字符串、标量或 table')
    return conn.send(kind == 'table' and encode(value) or tostring(value))
  end
  function sock:send_json(value) return conn.send(encode(value)) end
  function sock:send_binary(bytes) return conn.binary(bytes) end
  function sock:ping() return conn.ping() end
  function sock:close(code, reason) return conn.close(code, reason) end
  function sock:state() return conn.state() end
  function sock:is_open() return conn.open() end
  function sock:on(name, fn)
    assert(event_names[name], '未知 ws 事件：' .. tostring(name))
    assert(fn == nil or type(fn) == 'function', 'ws:on 回调必须是函数或 nil')
    callbacks[name] = fn
    return self
  end
  return sock
end
function ws.close_all() return host.close_all() end
