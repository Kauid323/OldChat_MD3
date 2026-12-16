-- Host installs the real audio bindings before executing this chunk on the Lua worker.
local host = ...
assert(type(host.media) == 'table' and type(host.music) == 'table', 'audio host unavailable')
media = host.media
music = host.music
