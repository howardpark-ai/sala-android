package hp.ops.calltest

import android.view.WindowInsets

// needs API 30, the app supports 29
internal fun ciProbeBars(): Int = WindowInsets.Type.statusBars()
