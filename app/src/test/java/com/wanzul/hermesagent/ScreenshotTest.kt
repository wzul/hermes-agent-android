package com.wanzul.hermesagent

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.view.ContextThemeWrapper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.core.app.ApplicationProvider
import com.wanzul.hermesagent.databinding.ActivityMainBinding
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the real layouts (no mock artwork) to PNG so the UI can be reviewed
 * without a device. Robolectric native graphics mode draws with the same
 * Android view code the APK runs.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], qualifiers = "w411dp-h891dp-xhdpi")
class ScreenshotTest {

    private fun render(view: View, name: String) {
        shadowOf(Looper.getMainLooper()).idle()
        val w = 411 * 2
        val h = 891 * 2
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val out = File("build/screenshots").apply { mkdirs() }.resolve("$name.png")
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("WROTE ${out.absolutePath} ${out.length()} bytes")
    }

    @Test
    fun mainScreen() {
        val activity = org.robolectric.Robolectric
            .buildActivity(androidx.activity.ComponentActivity::class.java)
            .setup()
            .get()
        val view = androidx.compose.ui.platform.ComposeView(activity)
        view.setContent {
            com.wanzul.hermesagent.ui.HermesTheme {
                com.wanzul.hermesagent.ui.ChatScreen(
                    state = com.wanzul.hermesagent.ui.ChatUiState(
                        messages = listOf(
                            UiMsg(1, MsgKind.USER, text = "Check whether the staging deploy finished, then summarise the failing test."),
                            UiMsg(2, MsgKind.RULE, text = "model · deepseek-v4.1-flash"),
                            UiMsg(9, MsgKind.TOOL, tool = "terminal", preview = "ssh ops@staging 'systemctl status hermes'", text = "0.6s", state = 1),
                            UiMsg(3, MsgKind.TOOL, tool = "read_file", preview = "tests/test_checkout.py", text = "0.2s", state = 1),
                            UiMsg(7, MsgKind.TOOL, tool = "grep", preview = "test_checkout_total", text = "0.9s", state = 1),
                            UiMsg(4, MsgKind.AGENT, text = "Staging is up. One test fails:\n\n**test_checkout_total** — expects `120.00`, got `119.99`.\n\n- rounding happens before the discount\n- fix: round once, after tax\n\n```\ntotal = round(subtotal * (1 - discount) * (1 + tax), 2)\n```"),
                            UiMsg(5, MsgKind.NOTE, text = "tokens 12.4k · 18.2s · local-c84d1c54"),
                            UiMsg(6, MsgKind.USER, text = "Then deploy it to staging", state = 2)
                        ),
                        busy = true,
                        activity = "tool · terminal",
                        busySince = System.currentTimeMillis() - 12_000,
                        link = Link.READY,
                        statusLine = "deepseek-v4.1-flash",
                        draft = "and rerun the suite after",
                        loading = false
                    ),
                    onSend = { },
                    onStop = { },
                    onAttach = { },
                    onClearAttachment = { },
                    onSettings = { },
                    onLongPress = { },
                    onDraftChange = { }
                )
            }
        }
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        val w = 411 * 2
        val h = 891 * 2
        activity.window.decorView.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        activity.window.decorView.layout(0, 0, w, h)
        repeat(6) { shadowOf(Looper.getMainLooper()).idle() }
        render(activity.window.decorView, "main")
    }


    /** Same thread content, rendered in whichever appearance the qualifiers select. */
    private fun renderChat(name: String) {
        val activity = org.robolectric.Robolectric
            .buildActivity(androidx.activity.ComponentActivity::class.java)
            .setup()
            .get()
        val view = androidx.compose.ui.platform.ComposeView(activity)
        view.setContent {
            com.wanzul.hermesagent.ui.HermesTheme {
                com.wanzul.hermesagent.ui.ChatScreen(
                    state = com.wanzul.hermesagent.ui.ChatUiState(
                        messages = listOf(
                            UiMsg(1, MsgKind.USER, text = "Check whether the staging deploy finished, then summarise the failing test."),
                            UiMsg(2, MsgKind.RULE, text = "model · deepseek-v4.1-flash"),
                            UiMsg(9, MsgKind.TOOL, tool = "terminal", preview = "ssh ops@staging 'systemctl status hermes'", text = "0.6s", state = 1),
                            UiMsg(3, MsgKind.TOOL, tool = "read_file", preview = "tests/test_checkout.py", text = "0.2s", state = 1),
                            UiMsg(7, MsgKind.TOOL, tool = "grep", preview = "test_checkout_total", text = "0.9s", state = 1),
                            UiMsg(4, MsgKind.AGENT, text = "Staging is up. One test fails:\n\n**test_checkout_total** — expects `120.00`, got `119.99`.\n\n- rounding happens before the discount\n- fix: round once, after tax\n\n```\ntotal = round(subtotal * (1 - discount) * (1 + tax), 2)\n```"),
                            UiMsg(5, MsgKind.NOTE, text = "tokens 12.4k · 18.2s · local-c84d1c54"),
                            UiMsg(6, MsgKind.USER, text = "Then deploy it to staging", state = 2)
                        ),
                        busy = true,
                        activity = "tool · terminal",
                        busySince = System.currentTimeMillis() - 12_000,
                        link = Link.READY,
                        statusLine = "deepseek-v4.1-flash",
                        draft = "and rerun the suite after"
                    ),
                    onSend = { }, onStop = { }, onAttach = { }, onClearAttachment = { },
                    onSettings = { }, onLongPress = { }, onDraftChange = { }
                )
            }
        }
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        val w = 411 * 2
        val h = 891 * 2
        activity.window.decorView.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        activity.window.decorView.layout(0, 0, w, h)
        repeat(6) { shadowOf(Looper.getMainLooper()).idle() }
        render(activity.window.decorView, name)
    }

    @Test
    fun chatDark() {
        org.robolectric.RuntimeEnvironment.setQualifiers("+night")
        renderChat("main-dark")
    }

    @Test
    fun sidebarScreen() {
        val app = ApplicationProvider.getApplicationContext<App>()
        val ctx = ContextThemeWrapper(app, R.style.Theme_Hermes)
        val b = ActivityMainBinding.inflate(LayoutInflater.from(ctx))
        val adapter = SessionAdapter(onClick = { })
        b.sessionList.layoutManager = LinearLayoutManager(ctx)
        b.sessionList.adapter = adapter
        adapter.submitList(
            SessionAdapter.build(
                listOf(
                    SessionInfo("local-1", "Compile Hermes agent as native Android", "7h ago", 0.0, "CHIP"),
                    SessionInfo("local-2", "CHIP - MCP Project", "1d ago", 0.0, "CHIP"),
                    SessionInfo("local-3", "CHIP - Plugin Dev", "2d ago", 0.0, "CHIP"),
                    SessionInfo("local-4", "JomForm checkout rounding", "5d ago", 0.0, "JOMFORM"),
                    SessionInfo("local-5", "Semak transaksi Dhiya Irdina", "17d ago", 0.0, "JOMFORM")
                )
            )
        )
        val drawer = b.root as androidx.drawerlayout.widget.DrawerLayout
        drawer.openDrawer(androidx.core.view.GravityCompat.START)
        b.root.measure(
            View.MeasureSpec.makeMeasureSpec(411 * 2, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(891 * 2, View.MeasureSpec.EXACTLY)
        )
        b.root.layout(0, 0, 411 * 2, 891 * 2)
        shadowOf(Looper.getMainLooper()).idle()
        render(b.root, "sidebar")
    }

    @Test
    fun botsScreen() {
        val app = ApplicationProvider.getApplicationContext<App>()
        val ctx = ContextThemeWrapper(app, R.style.Theme_Hermes)
        val b = ActivityMainBinding.inflate(LayoutInflater.from(ctx))
        val adapter = BotAdapter { }
        b.botList.layoutManager = LinearLayoutManager(ctx)
        b.botList.adapter = adapter
        b.sessionList.visibility = View.GONE
        b.botList.visibility = View.VISIBLE
        b.tabBots.setTextColor(android.graphics.Color.parseColor("#FFF8DC"))
        b.tabSessions.setTextColor(android.graphics.Color.parseColor("#9AA0B5"))
        adapter.submitList(
            listOf(
                ProfileInfo("default", "deepseek-v4.1-flash", true),
                ProfileInfo("chip", "deepseek-v4.1-flash", true),
                ProfileInfo("chip---cos", "deepseek-v4.1-flash", true),
                ProfileInfo("chip---plugin-development", "deepseek-v4.1-flash", true),
                ProfileInfo("jf-dev", "deepseek-v4.1-flash", true),
                ProfileInfo("jf-merger", "deepseek-v4.1-flash", true),
                ProfileInfo("jomform", "deepseek-v4.1-flash", true),
                ProfileInfo("wphost", "deepseek-v4.1-flash", false)
            )
        )
        val drawer = b.root as androidx.drawerlayout.widget.DrawerLayout
        drawer.openDrawer(androidx.core.view.GravityCompat.START)
        b.root.measure(
            View.MeasureSpec.makeMeasureSpec(411 * 2, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(891 * 2, View.MeasureSpec.EXACTLY)
        )
        b.root.layout(0, 0, 411 * 2, 891 * 2)
        shadowOf(Looper.getMainLooper()).idle()
        render(b.root, "bots")
    }

    @Test
    fun kanbanPanel() {
        val app = ApplicationProvider.getApplicationContext<App>()
        val ctx = ContextThemeWrapper(app, R.style.Theme_Hermes)
        val b = com.wanzul.hermesagent.databinding.ActivityPanelBinding.inflate(LayoutInflater.from(ctx))
        b.panelToolbar.title = "Kanban"
        b.panelProgress.visibility = View.GONE
        listOf("Boards", "Tasks").forEachIndexed { i, label ->
            val chip = android.widget.TextView(ctx).apply {
                text = label
                textSize = 12f
                setPadding(36, 18, 36, 18)
                setTextColor(android.graphics.Color.parseColor(if (i == 0) "#FFBF00" else "#9AA0B5"))
            }
            val lp = android.widget.LinearLayout.LayoutParams(-2, -2)
            lp.marginEnd = 42
            b.chips.addView(chip, lp)
        }
        b.panelText.text = """SLUG                      NAME                          COUNTS
default                   Default                       archived=148
chip                      CHIP Platform                 archived=7, done=16
jomform                   JomForm                       archived=4461, blocked=2,
                                                        done=125, scheduled=1, todo=5

Current board: jomform

Board: jomform (2 other boards)
✓ t_7a0e70bb  done      jf-deployer   release: cut the next release
✓ t_d081f5e8  done      jf-qa         verify v1.48.0 in prod
● t_3177b1b2  todo      jf-dev        settings palette -> tokens
● t_276ba723  blocked   jf-qa         verify v1.50.0 in prod"""
        b.panelStatus.text = "$ hermes kanban boards"
        render(b.root, "kanban")
    }

    @Test
    fun setupScreen() {
        val app = ApplicationProvider.getApplicationContext<App>()
        val ctx = ContextThemeWrapper(app, R.style.Theme_Hermes)
        val b = com.wanzul.hermesagent.databinding.ActivitySetupBinding.inflate(LayoutInflater.from(ctx))
        b.editHost.setText("agent.example.com")
        b.editPassword.setText("••••••••••")
        b.textStatus.text = "SSH OK\nhost key SHA256:3rbHNSxWEQzMqRcCpeLFMVYlycvdVm5BVtO3gcAuFDw\nbin /usr/local/bin/hermes\nversion Hermes Agent v0.22.5"
        render(b.root, "setup")
    }

    @Suppress("unused")
    private fun lp() = ViewGroup.LayoutParams.MATCH_PARENT
}