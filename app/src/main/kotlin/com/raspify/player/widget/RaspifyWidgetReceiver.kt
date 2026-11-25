package com.raspify.player.widget

import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver

/**
 * The widget's `AppWidgetProvider`, declared in the manifest with `res/xml/raspify_widget_info.xml`. It
 * only hands over [RaspifyWidget].
 */
class RaspifyWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = RaspifyWidget()
}
