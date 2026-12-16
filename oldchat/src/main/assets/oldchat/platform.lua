-- Loaded after runtime.lua, before package entry. The host table stays private.
-- Usage: globals.load(platformAsset, "@platform.lua", "t", globals).call(host)
local host = ...
local platform = assert(host.platform, '缺少平台桥接')
local read, call = platform.read, platform.call
local function async_call(op, params, callback)
  assert(callback == nil or type(callback) == 'function', '回调必须是函数')
  local function start(done) return call(op, params or {}, done) end
  if callback then return start(callback) end
  return await(start)
end
local function required()
  assert(read('logged_in'), '未登录')
end
local function chat_params(kind, id)
  assert(type(kind) == 'string', '聊天类型必须是 direct 或 group')
  assert(type(id) == 'string' or type(id) == 'number', '会话 ID 无效')
  return {type=kind, id=tostring(id)}
end
oc = {}
for _, name in ipairs({'logged_in','connected','syncing','banner','me','unread_total','conversations','friends','groups'}) do
  oc[name] = function() return read(name) end
end
function oc.user(uid) return read('user', tostring(uid)) end
function oc.messages(kind,id) return read('messages',kind,tostring(id)) end
function oc.rpc(method,params,callback)
  assert(type(method)=='string','RPC 方法名必须是字符串')
  local lower=method:lower()
  for _,prefix in ipairs({'auth.','sys.','oauth.','open.','pay.'}) do
    assert(lower:sub(1,#prefix)~=prefix,'小程序禁止调用 '..method)
  end
  assert(lower~='users.bindemail','小程序禁止调用 '..method)
  -- Keep the official contract: a function in argument two is not an omitted params object.
  assert(params==nil or type(params)=='table','参数必须是表（对象）')
  -- Reuse json.encode so nested json.array({}) retains its array shape.
  local encoded=json.encode(params or {})
  assert(encoded:sub(1,1)=='{','参数必须是表（对象）')
  return async_call('rpc',{method=method,params_json=encoded},callback)
end
oc.call = oc.rpc
function oc.load_messages(kind,id,callback)
  required()
  return async_call('load_messages',chat_params(kind,id),callback)
end
function oc.load_older(kind,id,callback)
  required()
  return async_call('load_older',chat_params(kind,id),callback)
end
function oc.send_text(kind,id,text,callback)
  required()
  assert(type(text)=='string' and #text>0,'消息文字不能为空')
  local p=chat_params(kind,id); p.text=text
  return async_call('send_text',p,callback)
end
function oc.send_image(kind,id,uri,callback)
  required()
  assert(type(uri)=='string','附件 URI 必须是字符串')
  local p=chat_params(kind,id); p.uri=uri
  return async_call('send_image',p,callback)
end
function oc.send_voice(kind,id,uri,duration_ms,callback)
  required()
  assert(type(uri)=='string','附件 URI 必须是字符串')
  assert(type(duration_ms)=='number' and duration_ms>=0,'语音时长无效')
  local p=chat_params(kind,id); p.uri=uri; p.duration_ms=duration_ms
  return async_call('send_voice',p,callback)
end
function oc.send_file(kind,id,uri,name,size,callback)
  required()
  assert(type(uri)=='string','附件 URI 必须是字符串')
  if type(name)=='function' then callback,name=name,nil end
  if type(size)=='function' then callback,size=size,nil end
  assert(name==nil or type(name)=='string','文件名必须是字符串')
  assert(size==nil or (type(size)=='number' and size>=0),'文件大小无效')
  local p=chat_params(kind,id); p.uri=uri; p.name=name; p.size=size
  return async_call('send_file',p,callback)
end
local function share_target(p,spec)
  local target=spec.target or spec.chat_id
  if type(target)=='table' then
    p.type=target.type or target.chat_type or spec.chat_type or 'direct'
    p.id=tostring(target.id or target.chat_id or '')
  elseif target~=nil then
    p.type=spec.chat_type or 'direct'; p.id=tostring(target)
  end
  return p
end
function oc.send_message(spec,callback)
  if type(spec)=='string' then spec={text=spec} end
  assert(type(spec)=='table','消息参数必须是文本或表')
  assert(spec.text==nil or type(spec.text)=='string','消息文字必须是字符串')
  assert(spec.image==nil or type(spec.image)=='string','图片 URI 必须是字符串')
  local p=share_target({text=spec.text,image=spec.image},spec)
  return async_call('send_message',p,callback)
end
function oc.share_file(spec,callback)
  if type(spec)=='string' then spec={path=spec} end
  assert(type(spec)=='table','文件参数必须是路径或表')
  local uri=spec.uri or spec.path
  assert(type(uri)=='string','文件路径必须是字符串')
  assert(spec.name==nil or type(spec.name)=='string','文件名必须是字符串')
  return async_call('share_file',share_target({uri=uri,name=spec.name},spec),callback)
end
function oc.upload_image(uri,callback)
  assert(type(uri)=='string','附件 URI 必须是字符串')
  return async_call('upload_image',{uri=uri},callback)
end
function oc.recall(kind,id,msg_id,callback)
  required()
  local p=chat_params(kind,id); p.msg_id=tostring(msg_id)
  return async_call('recall',p,callback)
end
function oc.mark_read(kind,id)
  call('mark_read',chat_params(kind,id),function() end)
end
function oc.sync(callback)
  -- The no-callback form is deliberately fire-and-forget, like the official API.
  return call('sync',{},callback or function() end)
end
function oc.media_url(ref,callback)
  assert(type(ref)=='string','媒体引用必须是字符串')
  return async_call('media_url',{ref=ref},callback)
end
local function navigate(op,p)
  -- Native navigation is callable from ordinary on_click handlers without async().
  return call(op,p or {},function(ok,err,code)
    if not ok and app and app.emit then app.emit('platform_error',op,err,code) end
  end)
end
function oc.open_chat(kind,id,title)
  local p=chat_params(kind,id); p.title=title
  return navigate('open_chat',p)
end
function oc.open_profile(uid,name) return navigate('open_profile',{uid=tostring(uid),name=name}) end
function oc.open_group(id,name) return navigate('open_group',{id=tostring(id),name=name}) end
function oc.open_moments(uid,title) return navigate('open_moments',{uid=uid and tostring(uid),title=title}) end
function oc.open_settings() return navigate('open_settings') end
function oc.open_login() return navigate('open_login') end
function oc.open_image(url,title)
  assert(type(url)=='string','图片地址必须是字符串')
  return navigate('open_image',{url=url,title=title})
end
function oc.oauth(options,callback)
  if type(options)=='function' then callback,options=options,{} end
  if type(options)=='string' then options={client_id=options} end
  options=options or {}
  assert(type(options)=='table','授权参数必须是 client_id 或表')
  return async_call('oauth',{options_json=json.encode(options)},callback)
end
function oc.pay(options,callback)
  if type(options)=='string' then options={prepay_id=options} end
  assert(type(options)=='table','支付参数必须是 prepay_id 或表')
  return async_call('pay',{options_json=json.encode(options)},callback)
end
function oc.typing_text(kind,id) return read('typing_text',kind,tostring(id)) end
function oc.typing(kind,id,on)
  local p=chat_params(kind,id); p.on=on~=false
  return call('typing',p,function(ok,err,code)
    if not ok and app and app.emit then app.emit('platform_error','typing',err,code) end
  end)
end
function oc.set_active_chat(kind,id)
  local p={}
  if kind~=nil or id~=nil then p=chat_params(kind,id) end
  return call('set_active_chat',p,function(ok,err,code)
    if not ok and app and app.emit then app.emit('platform_error','set_active_chat',err,code) end
  end)
end
return oc
