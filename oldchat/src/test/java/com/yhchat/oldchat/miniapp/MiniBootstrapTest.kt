package com.yhchat.oldchat.miniapp

import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.luaj.vm2.*

class MiniBootstrapTest {
    private val globals = Globals().apply { prepareMiniLua {} }
    private val queue = LinkedBlockingQueue<() -> Unit>()
    private val host = globals.load("""
        local n=0
        return {app={},create=function(kind,callback) return {kind=kind} end,
          prop=function(v,k,x) v[k]=x end,children=function(v,t) v.children=t end,
          show=function(v) shown=v end,module=function(name)
            n=n+1; if n==1 then error('first') end
            return function() return {build=function() return ui.page{title=name} end} end
          end}
    """.trimIndent()).call().checktable()

    private fun launch(code: String) {
        val asset = File("src/main/assets/oldchat/runtime.lua")
        globals.load(asset.readText(), "@runtime.lua").call(host)
        globals.launchEntry(globals.load(code, "@main.lua"))
    }

    @Test fun runsReturnedBuilderWithLaunchArgumentAndRendersBody() {
        launch("""
          return function(args)
            assert(args.scene=='home' and args.query and args.page=='')
            local label=ui.text{id='welcome',text='loading'}
            return ui.page{body=ui.scroll{children={label}},on_resume=function() ui.find('welcome').text='ready' end}
          end
        """)
        assertEquals("ready", globals.get("shown").get("children").get(1).get("children").get(1).get("text").tojstring())
    }

    @Test fun retriesFailedModuleAndDoesNotPushTwice() {
        launch("assert(not pcall(require,'pages.login')); return nav.push(require('pages.login').build())")
        assertEquals(1, globals.get("nav").get("depth").call().toint())
        assertEquals("pages.login", globals.get("shown").get("title").tojstring())
    }

    @Test fun callbackAndAsyncResumeReplaceLoadingText() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("loaded".toResponseBody()).build()
        }.build()
        val network = MiniNetwork({ queue.add(it) }, client)
        try {
            network.install(host)
            launch("""
              local a=ui.text('loading'); local b=ui.text('loading')
              return ui.page{children={a,b},on_resume=function()
                http.get('https://example.org',function(r,e) assert(r and r.ok,e); a.text=r.body end)
                async(function() local r=http.get('https://example.org'); b.text=r.body end)
              end}
            """)
            repeat(2) { checkNotNull(queue.poll(5, TimeUnit.SECONDS)).invoke() }
            for(i in 1..2) assertEquals("loaded", globals.get("shown").get("children").get(i).get("text").tojstring())
        } finally { network.close() }
    }
}
