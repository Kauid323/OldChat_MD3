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
        return {app={},create=function(kind,callback) return {kind=kind,callback=callback} end,
          prop=function(v,k,x) v[k]=x end,children=function(v,t) v.children=t end,
          show=function(v,depth) shown=v; level=depth end,module=function(name)
            n=n+1; if n==1 then error('first') end
            return function() return {build=function() return ui.page{title=name} end} end
          end}
    """.trimIndent()).call().checktable()

    private fun launch(code: String) {
        val asset = File("src/main/assets/oldchat/runtime.lua")
        globals.set("system_event", globals.load(asset.readText(), "@runtime.lua").call(host))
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

    @Test fun pageTabsKeepIconsBadgesSelectionAndReselection() {
        launch("""
            local page=ui.page{tabs={{title='Home',icon='home',view=ui.text('first')},
              {title='Inbox',icon='chat',badge=3,view=ui.text{id='target',text='second'}}},
              on_tab=function(index,same) assert(index==2 and same); nav.set_tab_badge(index,0) end}
            nav.push(page)
            nav.select_tab(2); nav.select_tab(99); nav.set_tab_badge(2,124)
            assert(shown.selected==2 and shown.tabs[2].badge==124 and shown.tabs[2].icon=='chat')
            assert(ui.find('target').text=='second')
            shown.callback('on_tab',2,true)
            assert(shown.tabs[2].badge==0 and shown.tabs[2].view.text=='second')
        """)
        assertEquals(1, globals.get("level").toint())
    }

    @Test fun backPopsVisibleNestedNavigatorBeforePage() {
        launch("""
            local left=ui.navigator{root=ui.text('a'),animate=false}
            local right=ui.navigator{root=ui.text('b'),on_change=function(d) depth=d end}
            nav.push(ui.page{title='main',tabs={{title='A',view=left},{title='B',view=right}}})
            left:push(ui.text('hidden')); right:push(ui.text('detail')); nav.select_tab(2)
            assert(right:can_pop() and depth==2 and not left.animate)
            nav.push(ui.page{title='other'}); assert(level==2)
            nav.replace(ui.page{title='replace'}); assert(level==2)
            app.back(); assert(level==1 and shown.title=='main')
            system_event('back'); assert(depth==1 and left:depth()==2 and not right:pop())
            right:push(ui.text('third')); right:replace(ui.text('new'))
            assert(right:depth()==2 and right:child(2).text=='new')
            assert(right:pop_to_root() and not right:can_pop())
        """)
        assertEquals(1, globals.get("level").toint())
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
