package com.example.treaty.wear.spike

import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationRequest

/**
 * Watch-face complication showing the iPhone link state ([LinkIndicator.state]).
 * Push-only (UPDATE_PERIOD_SECONDS = 0): [LinkIndicator.set] requests an update on every change.
 */
class LinkComplicationService : ComplicationDataSourceService() {

    override fun onComplicationRequest(request: ComplicationRequest, listener: ComplicationRequestListener) {
        listener.onComplicationData(build(request.complicationType, LinkIndicator.state))
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? = build(type, LinkState.LINKED)

    private fun build(type: ComplicationType, s: LinkState): ComplicationData? {
        val description = PlainComplicationText.Builder(s.long).build()
        val image = MonochromaticImage.Builder(Icon.createWithResource(this, s.icon)).build()
        return when (type) {
            ComplicationType.SHORT_TEXT ->
                ShortTextComplicationData.Builder(PlainComplicationText.Builder(s.short).build(), description)
                    .setMonochromaticImage(image)
                    .setTapAction(LinkIndicator.openApp(this))
                    .build()
            ComplicationType.MONOCHROMATIC_IMAGE ->
                MonochromaticImageComplicationData.Builder(image, description)
                    .setTapAction(LinkIndicator.openApp(this))
                    .build()
            else -> null
        }
    }
}
