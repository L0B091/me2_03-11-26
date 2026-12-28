package com.me2.android.data

import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class AvatarVideoPreferenceTest {
    @Test
    fun avatarVideoDefaultsOnAndPersistsOff() {
        val context: Context = RuntimeEnvironment.getApplication()
        val storage = SessionStorage(context)
        assertTrue(storage.isAvatarVideoEnabled())
        storage.setAvatarVideoEnabled(false)
        assertFalse(SessionStorage(context).isAvatarVideoEnabled())
        storage.setAvatarVideoEnabled(true)
        assertTrue(SessionStorage(context).isAvatarVideoEnabled())
    }
}
