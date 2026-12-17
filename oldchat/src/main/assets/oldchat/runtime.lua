-- Host functions are captured here and never exposed as general Java bindings.
local host = ...
local co = coroutine
coroutine = nil
local attrs, refs = setmetatable({}, {__mode='k'}), setmetatable({}, {__mode='k'})
local methods, meta, pages, modules, events = {}, {}, {}, {}, {}
local parents, results = setmetatable({}, {__mode='k'}), setmetatable({}, {__mode='k'})
local async_threads = setmetatable({}, {__mode='k'})
local live_fields={}
for key in ('text hint checked selected value visible enabled width height scroll_x scroll_y focused first_visible last_visible at_bottom playing duration position url poster autoplay loop muted controls'):gmatch('%S+') do live_fields[key]=true end
local unpack = table.unpack or unpack
local function pack(...) return {n=select('#',...),...} end
local notify
local reporting_error = false
local function report(err)
  local message=tostring(err)
  if host.log_error then host.log_error(message) else print('小程序出错：'..message) end
  if not reporting_error and notify then
    reporting_error=true; notify('error',message); reporting_error=false
  end
end
local function call(fn,...)
  local out=pack(pcall(fn,...))
  if not out[1] then report(out[2]); return nil end
  return unpack(out,2,out.n)
end
local function invoke(v,command,...)
  assert(host.method,'当前宿主不支持控件方法：'..command)
  return host.method(refs[v],command,...)
end
local function update(v,k,x)
  local p = attrs[v]
  if k=='children' then
    local clean={}
    for _,child in ipairs(x or {}) do
      if child~=false then
        assert(refs[child],'非法子控件')
        local ancestor=v
        while ancestor do assert(ancestor~=child,'控件不能包含自身或祖先'); ancestor=parents[ancestor] end
        clean[#clean+1]=child
      end
    end
    for _,child in ipairs(p.children) do if parents[child]==v then parents[child]=nil end end
    x=clean
    for _,child in ipairs(x) do
      local parent=parents[child]
      if parent and parent~=v then parent:remove(child) end
      parents[child]=v
    end
  elseif k=='body' then
    if x~=nil and x~=false then assert(refs[x],'body 必须是控件') end
    if p.body and parents[p.body]==v then parents[p.body]=nil end
    if x==false then x=nil end
    if x then
      local ancestor=v
      while ancestor do assert(ancestor~=x,'控件不能包含自身或祖先'); ancestor=parents[ancestor] end
      local parent=parents[x]
      if parent and parent~=v then parent:remove(x) end
      parents[x]=v
    end
  end
  p[k] = x
  if k=='root' and p.kind=='navigator' then
    assert(refs[x], 'navigator.root 必须是控件')
    update(v,'children',{x})
  elseif k == 'children' or k == 'body' then
    host.children(refs[v], p.body and {refs[p.body]} or (function()
      local t = {}
      for _,c in ipairs(p.children) do if c~=false then t[#t+1] = assert(refs[c], '非法子控件') end end
      return t
    end)())
    host.prop(refs[v], 'body', p.body ~= nil)
    if p.kind=='navigator' and p.on_change then call(p.on_change,#p.children) end
  elseif k == 'actions' then
    local actions = {}
    for i,a in ipairs(x or {}) do
      actions[i] = {text=a.text or '', icon=a.icon, description=a.description or a.content_description}
    end
    host.prop(refs[v], k, actions)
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
  if methods[k] then return methods[k] end
  if host.get and live_fields[k] then
    local value=host.get(refs[v],k)
    if value~=nil then return value end
  end
  return p[k]
end
meta.__newindex = update
meta.__metatable = false
local function draw(v,p,w,h,dt)
  local frame,g={},{}
  for op in ('clear save restore translate rotate scale fill color stroke line_cap line rect circle oval arc text alpha pixelated smooth image sprite tile triangles'):gmatch('%S+') do
    g[op]=function(...)
      assert(#frame<4096,'画布指令过多')
      local args=pack(...)
      local first=args[1]==g and 2 or 1
      local row={n=args.n-first+2,[1]=op}
      for i=first,args.n do row[i-first+2]=args[i] end
      frame[#frame+1]=row
      return g
    end
  end
  function g.poly(first,second,third)
    local points,close=first,second
    if first==g then points,close=second,third end
    assert(type(points)=='table' and #points<=1024 and #frame<4096)
    frame[#frame+1]={n=3,'poly',points,close}
    return g
  end
  function g.measure(first,second,third)
    local text,size=first,second
    if first==g then text,size=second,third end
    return host.measure(tostring(text or ''),size or 14)
  end
  function g.size() return w,h end
  function g.image_size(first,second)
    assert(host.canvas_image_size,'当前宿主不支持画布图片')
    return host.canvas_image_size(refs[v],first==g and second or first)
  end
  call(p.on_draw,g,w,h,dt or 0)
  host.frame(refs[v],frame)
end
local function make(kind,opts)
  local v = setmetatable({},meta)
  local p = {kind=kind,children={},visible=true,enabled=true,text='',checked=false}
  attrs[v] = p
  refs[v] = host.create(kind,function(name,...)
    return call(function(...)
    if name=='_draw' and p.on_draw then return draw(v,p,...)
    elseif name=='_touch' and p.on_touch then local action,x,y,width,height,time=...; return p.on_touch{action=action,x=x,y=y,width=width,height=height,time=time}
    elseif name=='_click' then return v:click()
    elseif name=='_change' then local k,x=...; p[k]=x
    elseif name=='_action' then local a=(p.actions or {})[(...)]; if a and a.on_click then a.on_click() end
    elseif p[name] then
      if name=='on_click' or name=='on_long_click' then return p[name](v) end
      return p[name](...)
    end
    end,...)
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
for kind in ('page canvas gl_canvas section web video lyrics navigator frame tag label loading_view column row stack box scroll hscroll card spacer space divider text button input image icon icon_button switch checkbox slider progress spinner select segmented radio tabs listview cell bubble loading avatar badge chip grid'):gmatch('%S+') do
  ui[kind]=function(opts) return make(kind,opts) end
end
ui.vbox,ui.hbox,ui.list=ui.column,ui.row,ui.column
ui.frame,ui.label,ui.box,ui.space=ui.stack,ui.text,ui.column,ui.spacer
function ui.is_view(v) return refs[v]~=nil end
function methods:set(t) for k,x in pairs(t) do self[k]=x end return self end
function methods:get(k)
  if host.get and live_fields[k] then local value=host.get(refs[self],k); if value~=nil then return value end end
  return attrs[self][k]
end
function methods:add(child,i)
  if self.kind=='navigator' then self:push(child); return child end
  assert(self.kind~='tabs','tabs 不能 add，请设置 items')
  assert(refs[child],'非法子控件')
  if parents[child] then parents[child]:remove(child) end
  local t=attrs[self].children; table.insert(t,i or #t+1,child); self.children=t; return child
end
function methods:remove(child)
  if child==nil then local parent=parents[self]; if parent then parent:remove(self) end; return end
  if attrs[self].body==child then self.body=nil; return end
  local t=attrs[self].children
  for i,c in ipairs(t) do if c==child or i==child then table.remove(t,i); parents[c]=nil; self.children=t; return end end
end
methods.remove_self=methods.remove
function methods:parent() return parents[self] end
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
function methods:click() if self.on_click then return call(self.on_click,self) end end
function methods:invalidate() self._invalidate=(self._invalidate or 0)+1 end
function methods:focus(show_keyboard)
  if host.method then return invoke(self,'focus',show_keyboard~=false) end
  self._focus=(self._focus or 0)+1
end
function methods:blur() return invoke(self,'blur') end
methods.redraw=methods.invalidate
function methods:request_frame() self:invalidate() end
function methods:size()
  assert(host.get,'当前宿主不支持读取控件尺寸')
  return host.get(refs[self],'width') or 0,host.get(refs[self],'height') or 0
end
function methods:position()
  if self.kind=='video' then assert(host.get,'当前宿主不支持视频状态读取'); return host.get(refs[self],'position') end
  return invoke(self,'position')
end
function methods:scroll_to(...) return invoke(self,'scroll_to',...) end
function methods:scroll_to_top(smooth) return invoke(self,'scroll_to_top',smooth==true) end
function methods:scroll_to_bottom(smooth) return invoke(self,'scroll_to_bottom',smooth==true) end
function methods:prepend_keep(n) self:refresh(); self._position=-n; self:invalidate() end
function methods:refresh() if self.kind=='listview' then self.items=self.items else self:invalidate() end end
function methods:set_items(t) self.items=t end
function methods:append(s) self.text=self.text..s end
function methods:select(i,fire) self.selected=i; if fire~=false and self.on_change then call(self.on_change,i) end end
function methods:post(fn)
  assert(type(fn)=='function','post 需要函数')
  return invoke(self,'post',function() call(fn) end)
end
function methods:insert(text) return invoke(self,'insert',tostring(text)) end
function methods:select_all() return invoke(self,'select_all') end
function methods:load(url) self.url=url end
function methods:eval(js) return invoke(self,'eval',js) end
function methods:go_back() return invoke(self,'go_back') end
function methods:set_lyrics(value) return invoke(self,'set_lyrics',value) end
function methods:set_time(ms,playing) return invoke(self,'set_time',ms,playing) end
function methods:seek_to(ms) return invoke(self,'seek_to',ms) end
function methods:first_visible() return self:get('first_visible') end
function methods:last_visible() return self:get('last_visible') end
function methods:at_bottom() return self:get('at_bottom') end
function methods:animate(props,on_end)
  local callback=on_end or props.on_end
  invoke(self,'animate',props,callback and function() call(callback,self) end)
  return self
end
for _,command in ipairs({'play','pause','seek','fullscreen','release'}) do
  methods[command]=function(self,...)
    assert(self.kind=='video','方法 '..command..' 需要视频控件')
    assert(host.video,'当前宿主不支持视频控制')
    return host.video(refs[self],command,...)
  end
end
function methods:set_url(url) self.url=url or '' end
methods.set_source=methods.set_url
function methods:set_poster(poster) self.poster=poster or '' end
function methods:set_muted(muted) self.muted=not not muted end
function methods:is_playing() assert(host.get,'当前宿主不支持视频状态读取'); return host.get(refs[self],'playing') end
function methods:duration() assert(host.get,'当前宿主不支持视频状态读取'); return host.get(refs[self],'duration') end
function ui.find(id)
  for i=#pages,1,-1 do local found=pages[i]:find(id); if found then return found end end
end
notify = function(name,...)
  local snapshot={}
  for i,fn in ipairs(events[name] or {}) do snapshot[i]=fn end
  for _,fn in ipairs(snapshot) do call(fn,...) end
end
app = host.app
app.launch = app.launch or {scene='home',page='',query={}}
ui.hide_keyboard = host.hide_keyboard
app.emit=notify
app.log=app.log or print
function app.on(name,fn) assert(type(fn)=='function','事件处理器必须是函数'); local t=events[name] or {}; events[name]=t; table.insert(t,fn); return fn end
function app.off(name,fn) local t=events[name] or {}; for i=#t,1,-1 do if not fn or t[i]==fn then table.remove(t,i) end end end
for _,name in ipairs({'delay','interval'}) do
  local timer=app[name]
  app[name]=function(ms,fn)
    if type(ms)=='function' then ms,fn=fn,ms end
    assert(type(fn)=='function','定时器需要回调函数')
    ms=math.max(name=='interval' and 1 or 0,tonumber(ms) or (name=='interval' and 1000 or 0))
    local id
    id=timer(ms,function() call(fn,id) end)
    return id
  end
end
function app.post(fn,...)
  assert(type(fn)=='function','app.post 需要函数')
  local args=pack(...)
  return app.delay(0,function() fn(unpack(args,1,args.n)) end)
end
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
function nav.set_title(title,sub) local p=nav.current(); if p then p.title=title or ''; if sub~=nil then p.subtitle=sub end end end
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
  if p then local f=p['on_'..name]; if f then call(f) end; if name~='destroy' then notify(name) end end
end
local function resolve(page,...)
  if type(page)=='function' then page=page(...) end
  if type(page)=='table' and not refs[page] then page=ui.page(page) end
  assert(refs[page],'入口需要返回 ui.page')
  for _,active in ipairs(pages) do assert(active~=page,'页面已经在导航栈中') end
  return page
end
local function finish(page,result)
  local callback=results[page]
  results[page]=nil
  if callback then call(callback,result) end
end
local function push(replace,page,...)
  page=resolve(page,...)
  assert(replace or #pages<32,'页面层级过多')
  lifecycle('pause')
  if replace and #pages>0 then
    lifecycle('destroy')
    local old=table.remove(pages)
    results[page],results[old]=results[old],nil
  end
  table.insert(pages,page); host.show(refs[page],#pages); lifecycle('resume'); return page
end
function nav.push(...) return push(false,...) end
function nav.replace(...) return push(true,...) end
function nav.push_for_result(page,params,callback)
  if type(params)=='function' and callback==nil then callback,params=params,nil end
  local function start(done)
    local target=resolve(page,params)
    results[target]=done
    local ok,err=pcall(push,false,target)
    if not ok then results[target]=nil; error(err,0) end
  end
  if callback then assert(type(callback)=='function','回调必须是函数'); return start(callback) end
  return await(start)
end
function nav.pop(n,result)
  if type(n)~='number' then if result==nil then result=n end; n=1 end
  n=math.min(#pages,math.max(1,math.floor(n)))
  if n==0 then return end
  lifecycle('pause')
  local removed={}
  for i=1,n do lifecycle('destroy'); removed[#removed+1]=table.remove(pages) end
  if #pages==0 then host.close(result) else host.show(refs[nav.current()],#pages); lifecycle('resume') end
  for _,page in ipairs(removed) do finish(page,result) end
end
function nav.pop_to_root(result) if #pages>1 then nav.pop(#pages-1,result) end end
local function popVisible(v)
  if not refs[v] or not v.visible or v.visibility=='gone' or v.visibility=='invisible' then return false end
  local tabs=v.tabs or (v.kind=='tabs' and v.items)
  if tabs and #tabs>0 then
    local item=tabs[math.max(1,math.min(#tabs,v.selected or 1))]
    if type(item)=='table' and popVisible(item.view or item) then return true end
  elseif v.kind=='navigator' then
    return popVisible(v:child(v:depth())) or v:pop()
  elseif v.body then if popVisible(v.body) then return true end
  else
    local children=v:children()
    for i=#children,1,-1 do if popVisible(children[i]) then return true end end
  end
  if v.bottom and popVisible(v.bottom) then return true end
  return false
end
local function dispatch_back()
  local p=nav.current()
  if popVisible(p) or (p and p.on_back and call(p.on_back)==true) then return end
  local handlers={}
  for i,fn in ipairs(events.back or {}) do handlers[i]=fn end
  for _,fn in ipairs(handlers) do if call(fn,#pages) then return end end
  nav.pop()
end
function app.back(result) return nav.pop(1,result) end
function nav.close(result) host.close(result) end
app.close,app.exit=nav.close,nav.close
ui.toast=app.toast
ui.screen=host.screen
ui.dp=host.dp
local running = 0
function async(fn,...)
  assert(type(fn)=='function','async 需要函数')
  assert(running < 32,'异步任务过多')
  running=running+1
  local thread=co.create(fn)
  async_threads[thread]=true
  local function resume(...)
    if not async_threads[thread] then return end
    local ok,wait=co.resume(thread,...)
    if not ok or co.status(thread)=='dead' then
      running=running-1
      async_threads[thread]=nil
      if not ok then report(wait) end
    elseif type(wait)=='function' then
      local resumed=false
      local function done(...)
        if resumed then return end
        resumed=true; resume(...)
      end
      local started,err=pcall(wait,done)
      if not started then
        if async_threads[thread] then async_threads[thread]=nil; running=running-1 end
        report(err)
      end
    else
      async_threads[thread]=nil; running=running-1
      report('async 协程只能通过 await 或 sleep 等待')
    end
  end
  resume(...)
  return thread
end
function await(wait)
  if type(wait)~='function' then return wait end
  assert(async_threads[co.running()],'这个调用需要传回调函数，或者放在 async(function() ... end) 里直接取返回值')
  return co.yield(wait)
end
function sleep(ms) return await(function(done) app.delay(ms,function() done(true) end) end) end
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
  ui[name]=function(...)
    local args=pack(...)
    local callback
    if type(args[args.n])=='function' then callback=args[args.n]; args[args.n]=nil; args.n=args.n-1 end
    local a,b,c=args[1],args[2],args[3]
    local opts={}
    local kind=name=='action_sheet' and 'choose' or name
    if kind=='menu' then
      if refs[a] then opts.anchor,opts.items=refs[a],b or {} else opts.items=a or {} end
    elseif kind=='choose' then
      if type(a)=='string' then opts.title,opts.items=a,b or {}
      elseif type(a)=='table' and a.items~=nil then for k,v in pairs(a) do opts[k]=v end
      else opts.items=a or {} end
    elseif type(a)=='table' then
      for k,v in pairs(a) do opts[k]=v end
    elseif kind=='prompt' then
      opts.title,opts.hint,opts.text=a or '输入',b or '',c or ''
    elseif kind=='alert' then
      if b~=nil then opts.title,opts.message=a,b else opts.message=a or '' end
    else
      opts.title,opts.message=a or '',b or a or ''
    end
    callback=callback or (kind=='alert' and opts.on_close) or opts.callback
    if callback then assert(type(callback)=='function','弹窗回调必须是函数') end
    local function start(done)
      local answered=false
      return host.dialog(kind,opts,function(result)
        if answered then return end
        answered=true
        if kind=='confirm' then result=result==true end
        if kind=='prompt' and result~=nil then result=tostring(result):match('^%s*(.-)%s*$') end
        if kind=='choose' and type(result)=='number' then
          local item=(opts.items or {})[result]
          local text=type(item)=='table' and (item.text or item.title) or item
          return done(result,text)
        end
        return done(result)
      end)
    end
    if callback or kind=='alert' then return start(function(...) if callback then call(callback,...) end end) end
    return await(start)
  end
end
function ui.loading(text)
  assert(host.loading,'当前宿主不支持加载框')
  return host.loading(text)
end
local current_dialog
function ui.dialog(opts)
  assert(type(opts)=='table','ui.dialog 需要属性表')
  assert(host.dismiss_dialog and host.dialog_showing,'当前宿主不支持自定义弹窗')
  local spec={}
  for k,value in pairs(opts) do spec[k]=value end
  if opts.view then spec.view=assert(refs[opts.view],'dialog.view 必须是控件') end
  local buttons=opts.buttons or {}
  assert(#buttons<=3,'自定义弹窗最多支持 3 个按钮')
  spec.buttons={}
  for i,button in ipairs(buttons) do
    assert(type(button)=='table','弹窗按钮必须是属性表')
    spec.buttons[i]=tostring(button.text or '')
  end
  local active=true
  local handle={}
  local function dismiss()
    if active and current_dialog==handle then host.dismiss_dialog() end
  end
  handle.dismiss,handle.close=dismiss,dismiss
  function handle.is_showing() return active and current_dialog==handle and host.dialog_showing() end
  host.dialog('dialog',spec,function(index)
    if not active then return end
    active=false
    if current_dialog==handle then current_dialog=nil end
    local button=index and buttons[index]
    if button and button.on_click then call(button.on_click) end
    if opts.on_dismiss then call(opts.on_dismiss) end
  end)
  current_dialog=active and handle or nil
  return handle
end
-- Host-dependent operations retain one callback/async contract and never fabricate success.
local function operation(start,callback)
  if callback~=nil then
    assert(type(callback)=='function','回调必须是函数')
    return start(function(...) call(callback,...) end)
  end
  return await(start)
end
function app.pick_image(callback)
  return operation(function(done) assert(host.pick,'当前宿主不支持选图'); return host.pick('image','image/*',done) end,callback)
end
function app.pick_file(mime,callback)
  if type(mime)=='function' then callback,mime=mime,nil end
  return operation(function(done) assert(host.pick,'当前宿主不支持选文件'); return host.pick('file',mime or '*/*',done) end,callback)
end
function app.camera(callback)
  return operation(function(done) assert(host.pick,'当前宿主不支持相机'); return host.pick('camera','image/*',done) end,callback)
end
if fs and fs.import then
  local import=fs.import
  function fs.import(uri,path,callback)
    return operation(function(done) return import(uri,path,done) end,callback)
  end
end
for _,name in ipairs({'share_card','share_moment','open_miniapp','request_background'}) do
  local native=app[name]
  if native then
    app[name]=function(value,callback)
      if type(value)=='function' then callback,value=value,nil end
      return operation(function(done) return native(value,done) end,callback)
    end
  end
end
app.clipboard_set=app.clipboard_set or app.copy
app.clipboard_get=app.clipboard_get or app.paste
function app.json_encode(...) return json.encode(...) end
function app.json_decode(...) return json.decode(...) end
for _,name in ipairs({'get','set','remove','clear'}) do
  app['storage_'..name]=function(...) return storage[name](...) end
end
function app.http_get(url,callback)
  assert(type(callback)=='function','app.http_get 需要回调函数')
  return http.get(url,function(resp,err)
    if resp and not resp.ok then return call(callback,nil,'HTTP '..tostring(resp.status)) end
    return call(callback,resp and resp.body,err)
  end)
end
for name,key in pairs({set_text='text',set_image='src',set_visible='visible',set_enabled='enabled',set_hint='hint',set_checked='checked'}) do
  app[name]=function(id,value) local view=ui.find(tostring(id)); if view then view[key]=value end end
end
for name,key in pairs({get_text='text',get_visible='visible',get_checked='checked'}) do
  app[name]=function(id) local view=ui.find(tostring(id)); if view then return view:get(key) end end
end
function app.append_text(id,text) local view=ui.find(tostring(id)); if view then view:append(text) end end
function app.focus(id) local view=ui.find(tostring(id)); if view then view:focus() end end
return function(event)
  if event=='close' then
    for thread in pairs(async_threads) do async_threads[thread]=nil end
    lifecycle('pause')
    local removed={}
    while #pages>0 do lifecycle('destroy'); removed[#removed+1]=table.remove(pages) end
    notify('destroy')
    for _,page in ipairs(removed) do finish(page,nil) end
    events={}
  elseif event=='back' then dispatch_back() else lifecycle(event) end
end
