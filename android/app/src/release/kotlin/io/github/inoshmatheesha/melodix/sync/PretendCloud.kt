package io.github.inoshmatheesha.melodix.sync

import android.content.Context
import io.github.inoshmatheesha.melodix.core.data.sync.CloudSetup

/** Only test builds can use a pretend Drive. */
@Suppress("UNUSED_PARAMETER")
internal fun pretendCloud(context: Context): CloudSetup? = null
