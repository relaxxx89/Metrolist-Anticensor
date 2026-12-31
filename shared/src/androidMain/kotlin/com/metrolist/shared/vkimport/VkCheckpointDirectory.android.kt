package com.metrolist.shared.vkimport

import com.metrolist.shared.youtube.playback.AndroidContextProvider
import java.io.File

internal actual fun vkCheckpointDirectory(): File = File(AndroidContextProvider.applicationContext.noBackupFilesDir, "vk-checkpoints")
