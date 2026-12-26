package ai.salamander.app.update

import ai.salamander.app.R
import ai.salamander.app.core.Words
import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/** The strip that shows [AppUpdate.banner] above the page. Main thread only. */
class UpdateBanner(context: Context, private val onAction: (AppUpdate.BannerAction) -> Unit) {
    private var shown: AppUpdate.Banner? = null
    private var stateOf: Class<*>? = null
    private var closedFor: Class<*>? = null // the close button hides the strip until the state changes

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()

    private val spinner = ProgressBar(context)
    private val message = TextView(context).apply {
        setTextColor(Color.parseColor("#E8E8E8"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    }
    private val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
    private val action = Button(context).apply {
        isAllCaps = false
        setOnClickListener { shown?.action?.let(onAction) }
    }
    private val close = Button(context).apply {
        text = Words.of(R.string.close)
        isAllCaps = false
        setOnClickListener {
            closedFor = stateOf
            view.visibility = View.GONE
        }
    }

    val view: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.parseColor("#2D2D2D"))
        setPadding(dp(12), dp(8), dp(12), dp(8))
        visibility = View.GONE
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(spinner, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(10) })
            addView(message, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(close)
            addView(action)
        })
    }

    val showing: Boolean get() = view.visibility == View.VISIBLE

    fun show(banner: AppUpdate.Banner?, state: Class<*>) {
        if (state != stateOf) closedFor = null
        stateOf = state
        shown = banner
        if (banner == null || closedFor == state) {
            view.visibility = View.GONE
            return
        }
        message.text = banner.text
        spinner.visibility = if (banner.spinning) View.VISIBLE else View.GONE
        bar.visibility = if (banner.percent != null) View.VISIBLE else View.GONE
        bar.progress = banner.percent ?: 0
        action.visibility = if (banner.action != null) View.VISIBLE else View.GONE
        action.text = banner.action?.label ?: ""
        close.visibility = if (banner.closable) View.VISIBLE else View.GONE
        view.visibility = View.VISIBLE
    }
}
