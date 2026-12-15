package com.yhchat.oldchat.api

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MomentPhotoTest {
    private val session = Session("test", 1, "name")

    @Test fun postsOrderedIdsAndReferencesIncludingCachedImages() {
        val api = OldChatApi { method, body, _ ->
            assertEquals("moments.create", method)
            assertEquals("[32,11,32]", body.getJSONArray("media_ids").toString())
            val refs = body.getJSONArray("media_urls")
            assertEquals(3, refs.length())
            assertEquals("ocmedia://id/32/orig", refs.getString(0))
            assertEquals("ocmedia://pub/11/orig", refs.getString(1))
            assertEquals(refs.getString(0), refs.getString(2))
            JSONObject()
        }
        val first = JSONObject().put("media_id", 32).put("media_ref", "ocmedia://id/32/orig")
        api.social.post(session, "", listOf(first, JSONObject().put("media_id", 11), first), 1)
    }

    @Test fun fallbackUrlAndTextOnlyOmitEmptyArrays() {
        val api = OldChatApi { _, body, _ ->
            assertFalse(body.has("media_ids"))
            if (body.getString("body").isEmpty()) assertEquals("https://example.org/p", body.getJSONArray("media_urls").getString(0))
            else assertFalse(body.has("media_urls"))
            JSONObject()
        }
        api.social.post(session, "", listOf(JSONObject().put("url", "https://example.org/p")), 1)
        api.social.post(session, "text", emptyList(), 0)
    }

    @Test fun uploadCompletionCarriesDimensionsAndKeepsServerReference() {
        val api = OldChatApi { method, body, _ -> when (method) {
            "media.uploadInit" -> JSONObject().put("upload_id", "id")
            "media.uploadChunk" -> JSONObject()
            "media.uploadComplete" -> {
                assertEquals(640, body.getInt("width"))
                assertEquals(480, body.getInt("height"))
                JSONObject().put("media_id", 7).put("media_ref", "ocmedia://pub/7/orig")
            }
            else -> error(method)
        } }
        val file = java.io.File.createTempFile("moment", ".jpg")
        try {
            file.writeBytes(byteArrayOf(1))
            val photo = api.uploadPhoto(session, file, Upload(MediaKind.IMAGE, "a.jpg", "image/jpeg", 640, 480)) {}
            assertEquals("ocmedia://pub/7/orig", photo.getString("media_ref"))
        } finally { file.delete() }
    }
}
