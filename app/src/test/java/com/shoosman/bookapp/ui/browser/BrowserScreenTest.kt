package com.shoosman.bookapp.ui.browser

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import com.shoosman.bookapp.data.Opds
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BrowserScreenTest {
    @Test fun catalogOpensWebViewDirectly() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val view = ComposeView(activity)
        val state = Bundle()
        try {
            view.setContent {
                BrowserScreen(Opds.WEBSITE, onBack = {}, onOpenBook = {}, onOpds = {}, history = state)
            }
            activity.setContentView(view)
            view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2100, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 1080, 2100)
            val web = requireNotNull(findBrowser(view))
            assertEquals("https://flibusta.is/", shadowOf(web).lastLoadedUrl)
        } finally {
            view.disposeComposition()
            controller.pause().stop().destroy()
        }
    }

    private fun findBrowser(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            findBrowser(view.getChildAt(i))?.let { return it }
        }
        return null
    }
}
