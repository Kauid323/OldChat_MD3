-- Load after runtime.lua and before the package entry. The host stays private.
local host = ...
local native = assert(host.services, '缺少宿主服务桥接')
local function operation(name, value, callback)
  assert(callback == nil or type(callback) == 'function', '回调必须是函数')
  local function start(done) return native.call(name, value, done) end
  if callback then return start(callback) end
  return await(start)
end
function ui.icons() return native.icons() end
for _, name in ipairs({'share_card', 'share_moment', 'open_miniapp'}) do
  app[name] = function(value, callback)
    if type(value) == 'function' then callback, value = value, nil end
    return operation(name, value, callback)
  end
end
function app.request_background(reason, callback)
  if type(reason) == 'function' then callback, reason = reason, nil end
  assert(reason == nil or type(reason) == 'string', '后台运行理由必须是字符串')
  return operation('request_background', reason, callback)
end
-- Background service ownership is not implemented by this host. Do not grant
-- a permission that would misleadingly promise timers/music survive exit.
function app.has_background_permission() return false end
function app.is_background_enabled() return false end
function app.set_background_enabled(enabled)
  assert(type(enabled) == 'boolean', '后台开关必须是布尔值')
  return false, '当前宿主尚未实现后台驻留服务', 'UNSUPPORTED'
end
return native
