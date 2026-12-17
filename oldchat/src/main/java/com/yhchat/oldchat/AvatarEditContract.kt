package com.yhchat.oldchat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract

internal data class AvatarEditRequest(val owner: String, val image: Uri)

/** Uploading starts after the user accepts a crop or chooses to upload the original. */
internal class AvatarEditContract : ActivityResultContract<AvatarEditRequest, Uri?>() {
    override fun createIntent(context: Context, input: AvatarEditRequest): Intent =
        context.destination<AvatarEditActivity>(input.owner).setData(input.image)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        if (resultCode == Activity.RESULT_OK) intent?.data else null
}
