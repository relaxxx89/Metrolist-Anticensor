package com.metrolist.shared.vkimport

import com.metrolist.shared.utils.XdgUtils
import java.io.File

internal actual fun vkCheckpointDirectory(): File = File(XdgUtils.getXdgDataHome(), "metrolist/vk-checkpoints")
