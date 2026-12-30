/*
 * Copyright 2026 PatchBox.
 * Derived from Morphe Manager (GPLv3).
 */

package app.morphe.manager.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.morphe.manager.BuildConfig
import app.morphe.manager.MainActivity
import app.morphe.manager.R
import app.morphe.manager.domain.repository.InstalledAppRepository
import app.morphe.manager.domain.repository.PatchBundleRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent

/**
 * Compact home-screen widget displaying PatchBox version, sources & patched counts,
 * with quick launch actions for Apps and Discover.
 */
class PatchBoxWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val (sourcesCount, patchedCount) = readCounts()
                val subtitle = if (sourcesCount >= 0 && patchedCount >= 0) {
                    "v${BuildConfig.VERSION_NAME} · $patchedCount patched · $sourcesCount sources"
                } else {
                    "v${BuildConfig.VERSION_NAME} · Tap to manage patches"
                }
                for (id in appWidgetIds) {
                    updateSingleWidget(context, appWidgetManager, id, subtitle)
                }
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun readCounts(): Pair<Int, Int> = runCatching {
        val koin = KoinJavaComponent.getKoin()
        val bundles = koin.get<PatchBundleRepository>().sources.value.size
        val patched = koin.get<InstalledAppRepository>().getAll().first().size
        bundles to patched
    }.getOrDefault(-1 to -1)

    companion object {
        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, PatchBoxWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val intent = Intent(context, PatchBoxWidgetProvider::class.java).apply {
                action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            }
            context.sendBroadcast(intent)
        }

        private fun updateSingleWidget(
            context: Context,
            manager: AppWidgetManager,
            widgetId: Int,
            subtitle: String
        ) {
            val views = RemoteViews(context.packageName, R.layout.patchbox_widget)
            views.setTextViewText(R.id.widget_subtitle, subtitle)

            val appsIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val appsPi = PendingIntent.getActivity(
                context,
                1001,
                appsIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, appsPi)
            views.setOnClickPendingIntent(R.id.widget_btn_apps, appsPi)

            val discoverIntent = Intent(context, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_DISCOVER
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val discoverPi = PendingIntent.getActivity(
                context,
                1002,
                discoverIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_btn_discover, discoverPi)

            manager.updateAppWidget(widgetId, views)
        }
    }
}
