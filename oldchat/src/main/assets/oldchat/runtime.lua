-- Host functions are captured here and never exposed as general Java bindings.
local host = ...
local co = coroutine
coroutine = nil
local attrs, refs = setmetatable({}, {__mode='k'}), setmetatable({}, {__mode='k'})
local methods, meta, pages, modules, events = {}, {}, {}, {}, {}
local function update(v,k,x)
  local p = attrs[v]
  p[k] = x
  if k=='root' and p.kind=='navigator' then
    assert(refs[x], 'navigator.root 必须是控件')
    update(v,'children',{x})
  elseif k == 'children' or k == 'body' then
    host.children(refs[v], p.body and {refs[p.body]} or (function()
      local t = {}
      for i,c in ipairs(p.children) do t[i] = assert(refs[c], '非法子控件') end
      return t
    end)())
    host.prop(refs[v], 'body', p.body ~= nil)
    if p.kind=='navigator' and p.on_change then p.on_change(#p.children) end
  elseif k == 'actions' then
    local names = {}
    for i,a in ipairs(x or {}) do names[i] = a.text or ({plus='＋',search='搜索',add='＋',more='···'})[a.icon] or a.icon or '操作' end
    host.prop(refs[v], k, names)
  elseif k=='tabs' or (k=='items' and p.kind=='tabs') then
    local list={}
    for i,item in ipairs(x or {}) do
      if type(item)=='table' then
        list[i]={title=item.title,text=item.text,icon=item.icon,view=refs[item.view] or refs[item],badge=item.badge}
      else list[i]={title=tostring(item)} end
    end
    host.prop(refs[v],k,list)
  elseif k=='bottom' then host.prop(refs[v],k,refs[x])
  elseif k == 'items' and p.kind == 'listview' then
    local children = {}
    assert(#x <= 2000, '列表过长')
    for i,item in ipairs(x) do children[i] = p.render and p.render(item,i) or ui.text{text=tostring(item)} end
    update(v,'children',children)
    host.prop(refs[v],k,x)
  elseif k ~= 'data' then host.prop(refs[v],k,x) end
end
meta.__index = function(v,k)
  local p = attrs[v]
  if k=='count' then return #(p.items or p.children) end
  return methods[k] or p[k]
end
meta.__newindex = update
meta.__metatable = false
local function draw(v,p,w,h)
  local frame,g={},{}
  for op in ('clear save restore translate rotate scale fill color stroke line_cap line rect circle oval arc text'):gmatch('%S+') do
    g[op]=function(_,...)
      assert(#frame<4096,'画布指令过多')
      frame[#frame+1]={op,...}
      return g
    end
  end
  function g:poly(points) assert(#points<=1024); frame[#frame+1]={'poly',table.unpack(points)} end
  function g:measure(text,size) return host.measure(text,size or 14) end
  p.on_draw(g,w,h)
  host.frame(refs[v],frame)
end
local function make(kind,opts)
  local v = setmetatable({},meta)
  local p = {kind=kind,children={},visible=true,enabled=true,text='',checked=false}
  attrs[v] = p
  refs[v] = host.create(kind,function(name,...)
    if name=='_draw' and p.on_draw then return draw(v,p,...)
    elseif name=='_touch' and p.on_touch then local action,x,y=...; return p.on_touch{action=action,x=x,y=y}
    elseif name=='_click' then return v:click()
    elseif name=='_change' then local k,x=...; p[k]=x
    elseif name=='_action' then local a=p.actions[(...)]; if a and a.on_click then a.on_click() end
    elseif p[name] then
      if name=='on_click' or name=='on_long_click' then return p[name](v) end
      return p[name](...)
    end
  end)
  if type(opts)=='string' then opts={text=opts} end
  opts = opts or {}
  if kind=='navigator' then p.animate=true end
  for k,x in pairs(opts) do if k~='items' and k~='children' and k~='body' and k~='root' then update(v,k,x) end end
  if opts.root then update(v,'root',opts.root) end
  if opts.items then update(v,'items',opts.items) end
  if opts.body then update(v,'body',opts.body) elseif opts.children then update(v,'children',opts.children) end
  return v
end
ui = {}
for kind in ('page canvas section web navigator frame tag label loading_view column row stack box scroll hscroll card spacer space divider text button input image icon icon_button switch checkbox slider progress spinner select segmented radio tabs listview cell bubble loading avatar badge chip grid'):gmatch('%S+') do
  ui[kind]=function(opts) return make(kind,opts) end
end
ui.vbox,ui.hbox,ui.list=ui.column,ui.row,ui.column
function ui.is_view(v) return refs[v]~=nil end
function methods:set(t) for k,x in pairs(t) do self[k]=x end return self end
function methods:get(k) return attrs[self][k] end
function methods:add(child,i) local t=attrs[self].children; table.insert(t,i or #t+1,child); self.children=t; return child end
function methods:remove(child)
  local t=attrs[self].children
  for i,c in ipairs(t) do if c==child or i==child then table.remove(t,i); self.children=t; return end end
end
function methods:clear() self.children={} end
function methods:children() return attrs[self].children end
function methods:child(i) return attrs[self].children[i] end
function methods:can_pop() return self.kind=='navigator' and #self:children()>1 end
function methods:depth() return self.kind=='navigator' and #self:children() or 0 end
local function navigate(v,child,replace)
  assert(v.kind=='navigator' and refs[child] and child~=v,'需要有效的导航控件')
  local stack=v:children()
  if stack[#stack]==child then return end
  local next={}
  for i,c in ipairs(stack) do
    if c~=child and (not replace or i<#stack) then next[#next+1]=c end
  end
  next[#next+1]=child
  v.children=next
end
function methods:push(child) navigate(self,child,false) end
function methods:replace(child) navigate(self,child,true) end
function methods:pop()
  if not self:can_pop() then return false end
  self:remove(self:depth()); return true
end
function methods:pop_to_root()
  if not self:can_pop() then return false end
  self.children={self:child(1)}; return true
end
function methods:find(id)
  if self.id==id then return self end
  if self.body then local found=self.body:find(id); if found then return found end end
  for _,item in ipairs(self.tabs or (self.kind=='tabs' and self.items) or {}) do
    local view=type(item)=='table' and (item.view or item)
    if refs[view] then local found=view:find(id); if found then return found end end
  end
  if self.bottom then local found=self.bottom:find(id); if found then return found end end
  for _,c in ipairs(self:children()) do local found=c:find(id); if found then return found end end
end
function methods:hide() self.visible=false end
function methods:show() self.visible=true end
function methods:toggle() self.visible=not self.visible; return self.visible end
function methods:click() if self.on_click then self.on_click(self) end end
function methods:invalidate() self._invalidate=(self._invalidate or 0)+1 end
function methods:focus() self._focus=(self._focus or 0)+1 end
function methods:scroll_to_top(smooth) self._smooth=smooth==true; self._position=1; self:invalidate() end
function methods:scroll_to_bottom(smooth) self._smooth=smooth==true; self._position=self.count; self:invalidate() end
function methods:prepend_keep(n) self:refresh(); self._position=-n; self:invalidate() end
function methods:refresh() self.items=self.items end
function methods:set_items(t) self.items=t end
function methods:append(s) self.text=self.text..s end
function methods:select(i,fire) self.selected=i; if fire~=false and self.on_change then self.on_change(i) end end
function methods:post(fn) app.post(fn) end
function ui.find(id) if nav.current() then return nav.current():find(id) end end
local function notify(name,...)
  for _,fn in ipairs(events[name] or {}) do fn(...) end
end
app = host.app
app.launch = {scene='home',page='',query={}}
ui.hide_keyboard = host.hide_keyboard
app.emit=notify
app.log=print
function app.on(name,fn) local t=events[name] or {}; events[name]=t; table.insert(t,fn); return fn end
function app.off(name,fn) local t=events[name] or {}; for i=#t,1,-1 do if not fn or t[i]==fn then table.remove(t,i) end end end
function app.post(fn) return app.delay(0,fn) end
function require(name)
  if modules[name]~=nil then return modules[name] end
  modules[name]=true
  local ok,out=pcall(function() return host.module(name)(name) end)
  if not ok then modules[name]=nil; error(out) end
  if out~=nil then modules[name]=out end
  return modules[name]
end
nav={}
function nav.current() return pages[#pages] end
function nav.depth() return #pages end
function nav.can_pop() return #pages>1 end
function nav.set_title(title,sub) local p=nav.current(); if p then p.title=title; p.subtitle=sub end end
function nav.set_actions(t) if nav.current() then nav.current().actions=t end end
function nav.select_tab(i)
  local p=nav.current()
  if p and p.tabs and p.tabs[i] then p.selected=i end
end
function nav.set_tab_badge(i,count)
  local p=nav.current()
  if p and p.tabs and p.tabs[i] then
    p.tabs[i].badge=math.max(0,tonumber(count) or 0)
    p.tabs=p.tabs
  end
end
local function lifecycle(name)
  local p=nav.current()
  if p then local f=p['on_'..name]; if f then f() end; if name~='destroy' then notify(name) end end
end
local function push(replace,page,...)
  if type(page)=='function' then page=page(...) end
  if type(page)=='table' and not refs[page] then page=ui.page(page) end
  assert(refs[page],'入口需要返回 ui.page')
  assert(#pages<32,'页面层级过多')
  lifecycle('pause')
  if replace and #pages>0 then lifecycle('destroy'); table.remove(pages) end
  table.insert(pages,page); host.show(refs[page],#pages); lifecycle('resume'); return page
end
function nav.push(...) return push(false,...) end
function nav.replace(...) return push(true,...) end
function nav.pop(n)
  lifecycle('pause')
  for i=1,math.min(#pages,type(n)=='number' and math.max(1,n) or 1) do lifecycle('destroy'); table.remove(pages) end
  if #pages==0 then nav.close() else host.show(refs[nav.current()],#pages); lifecycle('resume') end
end
function nav.pop_to_root() if #pages>1 then nav.pop(#pages-1) end end
local function popVisible(v)
  if not refs[v] or not v.visible or v.visibility=='gone' or v.visibility=='invisible' then return false end
  local tabs=v.tabs or (v.kind=='tabs' and v.items)
  if tabs and #tabs>0 then
    local item=tabs[math.max(1,math.min(#tabs,v.selected or 1))]
    if type(item)=='table' then return popVisible(item.view or item) end
  elseif v.kind=='navigator' then
    return popVisible(v:child(v:depth())) or v:pop()
  elseif v.body then return popVisible(v.body)
  else
    local children=v:children()
    for i=#children,1,-1 do if popVisible(children[i]) then return true end end
  end
  return false
end
function app.back()
  local p=nav.current()
  if popVisible(p) or (p and p.on_back and p.on_back()==true) then return end
  nav.pop()
end
function nav.close() host.close() end
app.close,app.exit=nav.close,nav.close
ui.toast=app.toast
ui.screen=host.screen
ui.dp=host.dp
local running = 0
function async(fn,...)
  assert(running < 32,'异步任务过多')
  running=running+1
  local thread=co.create(fn)
  local function resume(...)
    local ok,wait=co.resume(thread,...)
    if not ok or co.status(thread)=='dead' then
      running=running-1
      if not ok then error(wait) end
    else wait(resume) end
  end
  resume(...)
end
function await(wait)
  if type(wait)~='function' then return wait end
  return co.yield(wait)
end
function sleep(ms) return await(function(done) app.delay(ms,done) end) end
http={encode_uri=host.encode_uri}
function http.request(opts, callback)
  local function start(done)
    local function finish(resp,err)
      if resp and opts.json then resp.json=json.decode(resp.body) end
      if resp and resp.ok and opts.save_to then
        local ok,msg=fs.write(opts.save_to,resp.body)
        if not ok then return done(nil,msg) end
        resp.path=opts.save_to
      end
      return done(resp,err)
    end
    local spec={}
    for k,v in pairs(opts) do spec[k]=v end
    if type(spec.body)=='table' then spec.body=json.encode(spec.body); spec.encoded=true end
    return host.request(spec,finish)
  end
  if callback then return start(callback) end
  return await(start)
end
function http.get(url,opts,cb)
  if type(opts)=='function' then cb,opts=opts,nil end
  opts=opts or {}; opts.method='GET'; opts.url=url
  return http.request(opts,cb)
end
function http.post(url,body,opts,cb)
  if type(opts)=='function' then cb,opts=opts,nil end
  opts=opts or {}; opts.method='POST'; opts.url=url; opts.body=body
  return http.request(opts,cb)
end
function http.download(url,path,cb) return http.request({url=url,save_to=path},cb) end
ws={}
function ws.connect(url,opts)
  opts=opts or {}
  local sock={}
  local function dispatch(kind,...)
    if opts[kind] then opts[kind](...) end
    if kind=='on_message' and opts.on_json then
      local obj=json.decode(...); if obj then opts.on_json(obj) end
    end
  end
  local conn=host.connect(url,opts,dispatch)
  function sock:send(x) return conn.send(type(x)=='table' and json.encode(x) or x) end
  function sock:send_binary(x) return conn.binary(x) end
  function sock:close() conn.close() end
  function sock:is_open() return conn.open() end
  return sock
end
for _,name in ipairs({'alert','confirm','prompt','choose','action_sheet','menu'}) do
  ui[name]=function(opts,b,c)
    local cb = type(b)=='function' and b or c
    if name=='menu' then opts={items=refs[opts] and b or opts}
    elseif type(opts)=='string' then opts={title=opts,message=type(b)=='string' and b or ''} end
    if cb or name=='alert' then return host.dialog(name,opts,cb or function() end) end
    local result=await(function(done) host.dialog(name,opts,done) end)
    if type(result)=='number' then return result,opts.items[result] end
    return result
  end
end
return function(event)
  if event=='close' then
    lifecycle('pause')
    while #pages>0 do lifecycle('destroy'); table.remove(pages) end
    notify('destroy')
  elseif event=='back' then app.back() else lifecycle(event) end
end
