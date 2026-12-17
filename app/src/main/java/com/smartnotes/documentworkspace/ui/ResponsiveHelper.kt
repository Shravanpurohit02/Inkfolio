package com.smartnotes.documentworkspace.ui

import android.content.Context
import android.content.res.Configuration
import android.util.DisplayMetrics
import android.view.WindowManager

/**
 * Detects screen size and orientation at runtime so the UI can adapt:
 * - Phone portrait: 1-column grid, hamburger bottom sheet, compact nav
 * - Phone landscape: 2-column grid, persistent sidebar, larger nav
 * - Tablet (>= 600dp): 3-4 column grid, persistent sidebar, enlarged nav
 */
object ResponsiveHelper {

    /** True if smallest width >= 600dp (tablet class device) */
    fun isTablet(context: Context): Boolean {
        return context.resources.configuration.screenWidthDp >= 600
    }

    /** True if currently in landscape orientation */
    fun isLandscape(context: Context): Boolean {
        return context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    /** Available width in dp */
    fun widthDp(context: Context): Float {
        val dm = DisplayMetrics()
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm.defaultDisplay.getRealMetrics(dm)
        return dm.widthPixels / dm.density
    }

    /** Available height in dp */
    fun heightDp(context: Context): Float {
        val dm = DisplayMetrics()
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm.defaultDisplay.getRealMetrics(dm)
        return dm.heightPixels / dm.density
    }

    /** Number of project grid columns based on available width */
    fun projectGridColumns(widthDp: Float): Int {
        return when {
            widthDp >= 900 -> 4   // large tablet landscape
            widthDp >= 600 -> 3   // tablet
            widthDp >= 400 -> 2   // phone landscape
            else -> 1             // phone portrait
        }
    }

    /** Bottom navigation height based on device class */
    fun bottomNavHeight(context: Context): Int {
        return if (isTablet(context)) 64 else 56
    }

    /** Annotation toolbar button size based on device class */
    fun annotationButtonSize(context: Context): Int {
        return if (isTablet(context)) 48 else 44
    }

    /** True if sidebar should be shown persistently (landscape or tablet) */
    fun shouldShowSidebar(context: Context): Boolean {
        return isLandscape(context) || isTablet(context)
    }
}
