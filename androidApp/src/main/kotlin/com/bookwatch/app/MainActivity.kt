package com.bookwatch.app

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bookwatch.app.ui.Companies
import com.bookwatch.app.ui.EditTime
import com.bookwatch.app.ui.Fmt
import com.bookwatch.app.ui.LocalCompanies
import com.bookwatch.app.ui.Shell
import com.bookwatch.app.ui.Welcome
import com.bookwatch.app.ui.kit.Loading
import com.bookwatch.app.ui.kit.LocalCore
import com.bookwatch.app.ui.kit.LocalNav
import com.bookwatch.app.ui.kit.Nav
import com.bookwatch.app.ui.kit.NavHost
import com.bookwatch.app.ui.kit.load
import com.bookwatch.app.ui.takeReceipts
import com.bookwatch.app.ui.theme.BookWatchTheme
import com.bookwatch.app.ui.theme.isDarkTheme
import com.bookwatch.shared.schema.Tables
import kotlinx.coroutines.flow.collectLatest

class MainActivity : ComponentActivity() {
    private val core by lazy { (application as BookWatchApp).core }
    private lateinit var nav: Nav
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) core.store.poke("time_entry") } // The timer may be running already.

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        nav = Nav(core)
        if (savedInstanceState == null) handle(intent)
        setContent {
            val settings by core.settings.settings.collectAsStateWithLifecycle()
            val dark = isDarkTheme(settings)
            SideEffect {
                val style = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(style, style)
                Fmt.hour24 = when (settings.clock) { ClockFormat.System -> DateFormat.is24HourFormat(this); ClockFormat.H12 -> false; ClockFormat.H24 -> true }
            }
            val snack = remember { SnackbarHostState() }
            LaunchedEffect(Unit) { core.messages.collectLatest { snack.showSnackbar(it, withDismissAction = true) } }
            CompositionLocalProvider(LocalCore provides core, LocalNav provides nav) {
                BookWatchTheme(settings) {
                    Surface(color = MaterialTheme.colorScheme.background) {
                        Box(Modifier.fillMaxSize()) {
                            val companies by load("company", "_link") { c -> Companies(c.companies().mapNotNull { c.store.get(Tables.company, it) }) }
                            val joined by load("_link") { it.companies().size }
                            when {
                                companies == null || joined == null -> Loading()
                                joined == 0 -> NavHost(nav) { Welcome() }
                                else -> CompositionLocalProvider(LocalCompanies provides companies!!) { NavHost(nav) { Shell() }; com.bookwatch.app.ui.VersionNews() }
                            }
                            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(bottom = 72.dp))
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handle(intent) }

    private fun handle(intent: Intent) {
        when (intent.action) {
            TimerNotifier.STOP_EDIT -> core.act({ e: com.bookwatch.shared.schema.TimeEntry -> nav.open { EditTime(e.id, e.companyId) } }) { core.time.punchOut() }
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val uri = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableExtra(Intent.EXTRA_STREAM)
                if (uri != null) takeReceipts(core, nav, listOf(uri), "shared")
            }
        }
    }

    override fun onStart() {
        super.onStart()
        core.syncer.opened()
    }

    override fun onStop() {
        super.onStop()
        LauncherIcon.update(this, core.settings.now.holidayThemes)
    }

    /** Asked when the timer is first started, where it is plain what it is for. */
    fun wantNotifications() { if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }
}
