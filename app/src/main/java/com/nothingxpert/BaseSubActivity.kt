package com.nothingxpert

import android.os.Bundle
import android.view.View
import androidx.activity.addCallback
import androidx.annotation.IdRes
import androidx.annotation.LayoutRes
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar

/**
 * Shared chrome for sub-screens: edge-to-edge system bar insets, toolbar wiring,
 * and consistent back navigation animation.
 */
abstract class BaseSubActivity : BaseActivity() {

    protected fun setupSubScreen(
        @LayoutRes layoutResId: Int,
        @StringRes titleResId: Int,
        @IdRes bottomInsetViewId: Int = R.id.settings_container
    ) {
        onBackPressedDispatcher.addCallback(this) {
            finish()
            applyForwardAnimation()
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(layoutResId)

        findViewById<AppBarLayout>(R.id.appbar)?.let { appBar ->
            ViewCompat.setOnApplyWindowInsetsListener(appBar) { view, insets ->
                val statusBarInsets = insets.getInsets(WindowInsetsCompat.Type.statusBars())
                view.updatePadding(top = statusBarInsets.top)
                insets
            }
        }

        findViewById<View>(bottomInsetViewId)?.let { target ->
            ViewCompat.setOnApplyWindowInsetsListener(target) { view, insets ->
                val navInsets = insets.getInsets(
                    WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.systemGestures()
                )
                view.updatePadding(bottom = navInsets.bottom)
                insets
            }
        }

        val toolbar: MaterialToolbar = findViewById(R.id.toolbar)
        toolbar.title = getString(titleResId)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        applyForwardAnimation()
        return true
    }

    protected fun replaceSettingsFragment(savedInstanceState: Bundle?, fragmentFactory: () -> androidx.fragment.app.Fragment) {
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.settings_container, fragmentFactory())
                .commit()
        }
    }
}
