-- Optional native-compute bootstrap. Load after installMiniCompute and runtime.lua.
-- All computation stays in explicitly installed LuaUserdata APIs; no Java bindings are exposed.
-- No additional host callbacks are required for buf/gfx3d. wasm.load uses the host's validated
-- resolveBytes callback, but this version deliberately reports its missing MVP execution engine.
local buffer = assert(buf, '缺少原生 buf 桥接')
local math3d = assert(gfx3d, '缺少原生 gfx3d 桥接')
local webassembly = assert(wasm, '缺少 wasm 能力声明')
assert(type(buffer.alloc) == 'function', '缺少 buf.alloc')
assert(type(math3d.project_mesh) == 'function', '缺少 gfx3d.project_mesh')
return { buf = buffer, gfx3d = math3d, wasm = webassembly }
