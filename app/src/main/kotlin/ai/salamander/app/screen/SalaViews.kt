package ai.salamander.app.screen

import ai.salamander.app.R
import ai.salamander.app.update.AppUpdate
import ai.salamander.app.update.UpdateBanner
import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** The screen's view tree: the page, what shows over it, the sign-in bar and the probe panel. */
class SalaViews(private val activity: Activity, web: View, private val actions: Actions) :
    Screens {
    interface Actions {
        fun copyReport()
        fun switchAccount()
        fun signIn()
        fun toggleMenu()
        fun retry()
        fun update()
        fun cancelUpdate()
    }

    // the update button and its status line, one pair on the signed-out screen and one on the
    // sign-in bar (the same AppUpdater as the sidebar's): both follow the updater's state
    private val updateButtons = ArrayList<Button>()
    private val updateNotes = ArrayList<TextView>()

    private val probeText = TextView(activity).apply {
        typeface = Typeface.MONOSPACE
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        setTextColor(Color.parseColor(LIGHT))
        setTextIsSelectable(true)
        setPadding(dp(6), dp(2), dp(6), dp(2))
    }
    private val menu = menu()
    private val signInBarUpdate = updateControls(0, Gravity.END).apply { visibility = View.GONE }

    private val signInBarNote = linkNote(Gravity.END)
    private val signedOutNote = linkNote(Gravity.CENTER)

    override var linkNoteShown = false
        set(value) {
            field = value
            signInBarNote.show(value && signInButtonShown)
            signedOutNote.show(value)
        }

    // the update controls and the link note under the button show and hide with it, whoever sets the visibility
    private val signInButton = object : Button(activity) {
        override fun setVisibility(visibility: Int) {
            super.setVisibility(visibility)
            signInBarUpdate.visibility = visibility
            signInBarNote.visibility = if (linkNoteShown) visibility else View.GONE
        }
    }.apply {
        setText(R.string.sign_in)
        small()
        visibility = View.GONE
        setOnClickListener { actions.signIn() }
    }
    private val coverScreen = overlay(clickable = true).apply {
        addView(ProgressBar(activity))
        addView(
            title(R.string.tap_opening, 16f),
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(16) },
        )
    }
    private val signedOutScreen = overlay(clickable = true).apply {
        addView(title(R.string.signed_out_title, 20f))
        addView(action(R.string.signed_out_sign_in) { actions.signIn() }, below(24))
        addView(signedOutNote)
        addView(updateControls(12, Gravity.CENTER))
    }
    private val failedScreen = overlay(clickable = true).apply {
        addView(title(R.string.load_failed_title, 20f))
        addView(action(R.string.load_failed_retry) { actions.retry() }, below(24))
    }
    private val banner = UpdateBanner(activity) { action ->
        if (action == AppUpdate.BannerAction.CANCEL) actions.cancelUpdate() else actions.update()
    }

    val root: View = root(web)

    override var coverShown: Boolean
        get() = coverScreen.visibility == View.VISIBLE
        set(value) = coverScreen.show(value)
    override var failedShown: Boolean
        get() = failedScreen.visibility == View.VISIBLE
        set(value) = failedScreen.show(value)
    override var signedOutShown: Boolean
        get() = signedOutScreen.visibility == View.VISIBLE
        set(value) = signedOutScreen.show(value)
    override var signInButtonShown: Boolean
        get() = signInButton.visibility == View.VISIBLE
        set(value) = signInButton.show(value)

    var menuOpen = SalaLogic.PANEL_OPEN_AT_START
        set(value) {
            field = value
            menu.show(value)
        }

    fun showProbe(text: String) {
        probeText.text = text
    }

    /** The check build's way to tap Update without a session. */
    fun showSignInUpdate() = signInBarUpdate.show(true)

    fun showUpdate(state: AppUpdate.State, installedName: String) {
        val label = AppUpdate.signedOutLabel(state)
        val note = AppUpdate.signedOutNote(state, installedName)
        for (button in updateButtons) {
            button.text = label ?: activity.getString(R.string.signed_out_update)
            button.isEnabled = label != null
        }
        banner.show(AppUpdate.banner(state, installedName), state.javaClass)
        // the strip already says it
        for (line in updateNotes) line.text = if (banner.showing) "" else note
    }

    private fun root(web: View): View {
        // the handle: a bare pill at the top edge, the way in to the probe panel
        val handle = FrameLayout(activity).apply {
            setBackgroundColor(Color.parseColor(DARK))
            contentDescription = "menu: probe panel"
            setOnClickListener { actions.toggleMenu() }
            setOnLongClickListener {
                actions.toggleMenu()
                true
            }
        }
        val stage = FrameLayout(activity).apply {
            addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(coverScreen, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(menu, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
            addView(failedScreen, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(signedOutScreen, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val signInSize = LinearLayout.LayoutParams(WRAP_CONTENT, dp(48)).apply {
            gravity = Gravity.END
            marginEnd = dp(4)
        }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(DARK))
            addView(handle, LinearLayout.LayoutParams(MATCH_PARENT, dp(HANDLE_DP)))
            addView(signInButton, signInSize)
            addView(signInBarNote, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(signInBarUpdate, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(banner.view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(stage, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val types = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            val inset = insets.getInsets(types)
            view.setPadding(inset.left, inset.top, inset.right, inset.bottom)
            WindowInsetsCompat.CONSUMED
        }
        return root
    }

    /** The probe panel, hidden until the handle opens it. */
    private fun menu(): View {
        val scroll = ScrollView(activity).apply { addView(probeText) }
        val copy = Button(activity).apply {
            setText(R.string.copy_report)
            small()
            setOnClickListener { actions.copyReport() }
        }
        val switch = Button(activity).apply {
            setText(R.string.switch_account)
            small()
            setOnClickListener { actions.switchAccount() }
        }
        fun side() = LinearLayout.LayoutParams(WRAP_CONTENT, dp(48)).apply { marginEnd = dp(4) }
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // dark with light text: readable whatever the system theme
            setBackgroundColor(Color.parseColor(DARK))
            addView(scroll, LinearLayout.LayoutParams(0, dp(120), 1f))
            addView(switch, side())
            addView(copy, side())
        }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            visibility = View.GONE
        }
    }

    private fun linkNote(textGravity: Int) = title(R.string.sign_in_link_not_verified, 14f).apply {
        gravity = textGravity
        setPadding(dp(24), dp(8), dp(24), dp(8))
        visibility = View.GONE
    }

    /** One update button with its status line under it; a tap is the updater's own. */
    private fun updateControls(topMarginDp: Int, noteGravity: Int): View {
        val button = action(R.string.signed_out_update) { actions.update() }
        val note = TextView(activity).apply {
            setTextColor(Color.parseColor(LIGHT))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = noteGravity
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        updateButtons.add(button)
        updateNotes.add(note)
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(button, below(topMarginDp))
            addView(note)
        }
    }

    private fun overlay(clickable: Boolean) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(Color.parseColor(DARK))
        isClickable = clickable // takes the touches: the page under it is not usable
        visibility = View.GONE
    }

    private fun title(text: Int, sizeSp: Float) = TextView(activity).apply {
        setText(text)
        setTextColor(Color.parseColor(LIGHT))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        gravity = Gravity.CENTER
    }

    private fun action(text: Int, onClick: () -> Unit) = Button(activity).apply {
        setText(text)
        setOnClickListener { onClick() }
    }

    private fun below(topMarginDp: Int) =
        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(topMarginDp) }

    private fun Button.small() {
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        minHeight = 0
        minimumHeight = 0
        setPadding(dp(8), 0, dp(8), 0)
    }

    private fun View.show(shown: Boolean) {
        visibility = if (shown) View.VISIBLE else View.GONE
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private companion object {
        const val DARK = "#1E1E1E"
        const val LIGHT = "#E8E8E8"
        const val HANDLE_DP = 16
    }
}
