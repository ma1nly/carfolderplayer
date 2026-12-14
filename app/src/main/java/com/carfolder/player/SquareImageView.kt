package com.carfolder.player

import android.content.Context
import android.util.AttributeSet
import android.widget.ImageView

/** A square as tall as the space given to it, but never wider than the parent. */
class SquareImageView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    ImageView(context, attrs) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val side = if (width == 0) height else minOf(width, height)
        setMeasuredDimension(side, side)
    }
}
