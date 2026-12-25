package dev.carlink.launcher

import androidx.car.app.*
import android.content.*
import android.graphics.*
import android.view.*
import android.widget.*

internal object DisplayPanels {
    private val panels = linkedSetOf<CockpitPanel>()
    val owner: CockpitPanel?
        get() = panels.lastOrNull { it.display?.displayId != Display.DEFAULT_DISPLAY } ?: panels.lastOrNull()
    fun attach(panel: CockpitPanel) { panels.add(panel) }
    fun detach(panel: CockpitPanel) {
        panels.remove(panel)
    }
}
