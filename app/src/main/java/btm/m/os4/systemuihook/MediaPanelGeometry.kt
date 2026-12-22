// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import btm.m.os4.systemuihook.ControlCenterAccess.call

// The plugin's AnimValue, ViewLocValue and ViewValue have immutable endpoints. Never cache
// the animator's live fractions or the delegate's views along with these coordinates.
internal class MediaPanelGeometry(val source: Any) {
    class Bounds(
        val left: Float,
        val top: Float,
        val width: Float,
        val height: Float,
        val locLeft: Float,
        val locTop: Float,
    )

    private fun number(target: Any, name: String) = (call(target, name) as? Number)?.toFloat() ?: 0f

    private fun bounds(name: String, window: Boolean = false): Bounds? {
        val value = call(source, name) ?: return null
        return Bounds(
            number(value, "getLeft"), number(value, "getTop"),
            number(value, "getWidth"), number(value, "getHeight"),
            if (window) number(value, "getLocLeft") else 0f,
            if (window) number(value, "getLocTop") else 0f,
        )
    }

    val fromContent = bounds("getFromContent", window = true)
    val toContent = bounds("getToContent", window = true)
    val toMetaInfo = bounds("getToMetaInfo", window = true)
    val fromCover = bounds("getFromCover", window = true)
    val fromCoverRadius = number(source, "getFromCoverRadius")
    val toCoverParent = bounds("getToCoverParent")
    val toAppIcon = bounds("getToAppIconContainer")
    val fromTitle = bounds("getFromTitle", window = true)
    val toTitle = bounds("getToTitle")
    val fromArtist = bounds("getFromArtist", window = true)
    val toSubtitle = bounds("getToSubtitle")
    val fromNoPlay = bounds("getFromNoPlay", window = true)
    val toNoPlay = bounds("getToNoPlay")
    val fromAudio = bounds("getFromAudioContainer", window = true)
    val toAudio = bounds("getToAudioContainer")
    val fromPrev = bounds("getFromAudioPrev")
    val toPrev = bounds("getToAudioPrev")
    val fromPlay = bounds("getFromAudioPlay")
    val toPlay = bounds("getToAudioPlay")
    val fromNext = bounds("getFromAudioNext")
    val toNext = bounds("getToAudioNext")
    val toProgress = bounds("getToProgressContainer")
    val toVolume = bounds("getToVolumeContainer")
}
