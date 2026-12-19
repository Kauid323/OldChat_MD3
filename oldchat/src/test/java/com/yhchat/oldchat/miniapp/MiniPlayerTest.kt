package com.yhchat.oldchat.miniapp

import android.os.Looper
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MiniPlayerTest {
    @Test fun storeValidatesDigestAndManifestBeforeReplacingInstalledVersion() {
        val packages = MiniPackages(RuntimeEnvironment.getApplication(), "oldchat:17")
        fun cip(version: Int) = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write("""{"name":"Demo","version":$version,"id":"demo"}""".toByteArray())
                zip.putNextEntry(ZipEntry("main.lua")); zip.write("return ui.page{}".toByteArray())
            }
        }.toByteArray()
        packages.install(cip(1).inputStream())
        val bytes = cip(2)
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertThrows(IllegalArgumentException::class.java) { packages.install(bytes.inputStream(), "demo", 2, "bad") }
        assertThrows(IllegalArgumentException::class.java) { packages.install(bytes.inputStream(), "another", 2, sha) }
        assertThrows(IllegalArgumentException::class.java) { packages.install(bytes.inputStream(), "demo", 3, sha) }
        assertEquals(1, packages.installed().single().version)
        packages.install(bytes.inputStream(), "demo", 2, sha)
        assertEquals(2, packages.installed().single().version)
    }

    @Test fun installAndOpenCipWithRealStorageWidgetsAndDeferredNavigation() {
        val context = RuntimeEnvironment.getApplication()
        val packages = MiniPackages(context, "oldchat:16")
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            fun add(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name)); zip.write(body.toByteArray()); zip.closeEntry()
            }
            add("manifest.json", """{"id":"test.demo","version":1,"name":"Demo"}""")
            add("main.lua", """
                local home=require('pages.home')
                return function(args)
                  return ui.page{title='加载中',on_resume=function()
                    storage.set('scene',args.scene)
                    app.post(function() nav.replace(home.build) end)
                  end}
                end
            """)
            add("pages/home.lua", """
                return {build=function()
                  assert(fs.write('images/icon.img','sample'))
                  return ui.page{title='首页',body=ui.scroll{children={ui.text(storage.get('scene')),ui.button('确定'),
                    ui.image{src=fs.path('images/icon.img')}}}}
                end}
            """)
        }
        packages.install(archive.toByteArray().inputStream())
        val provider = com.yhchat.canary.messaging.OldChatProvider(
            com.yhchat.oldchat.wire.OldChatTransport(), com.yhchat.canary.messaging.OldChatSessionStore(context), context)
        val runtime = MiniRuntime(context, packages.installed().single(), provider, "oldchat:16", {}, {})
        try {
            runtime.start()
            val deadline = System.nanoTime() + 10_000_000_000L
            while (runtime.page?.props?.get("title") != "首页" && runtime.errorText == null && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertNull(runtime.errorText)
            val page = checkNotNull(runtime.page)
            assertEquals("首页", page.props["title"])
            assertEquals("home", page.children.single().children.first().props["text"])
            val image = page.children.single().children.last().props["imageFile"] as File
            assertArrayEquals("sample".toByteArray(), image.readBytes())
        } finally { runtime.dispose() }
    }
}
