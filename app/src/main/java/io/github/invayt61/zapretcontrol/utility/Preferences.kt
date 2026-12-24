package io.github.invayt61.zapretcontrol.utility

import android.content.Context

fun Context.getPreferences() = getSharedPreferences("zapret-control", Context.MODE_PRIVATE)
