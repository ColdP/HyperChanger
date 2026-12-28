package io.github.amadeusssssss.hypertransit

/**
 * Isolated identifiers, actions, and preference keys for HyperTransitIsland.
 *
 * Kept separate from HyperMusicCover so both modules can coexist on the same device
 * without colliding on broadcasts, notification channels, or LSPosed scopes.
 */
object TransitContract {
    const val PKG_AMAP = "com.autonavi.minimap"
    const val PKG_SYSUI = "com.android.systemui"
    const val PKG_HMC = "com.github.zyl6932.HyperMusicCover"

    const val ACTION_AMAP_PROBE = "io.github.amadeusssssss.hypertransit.AMAP_PROBE"
    const val ACTION_SYSUI_PROBE = "io.github.amadeusssssss.hypertransit.SYSUI_PROBE"
    const val ACTION_RIDE_EXIT = "io.github.amadeusssssss.hypertransit.RIDE_EXIT"

    const val CHANNEL_ID = "ht_transit"
    const val HMC_CHANNEL_ID = "mc_transit"

    const val EXTRA_OWNER = "ht_transit_owner"
    const val OWNER_VALUE = "hypertransit"
    const val EXTRA_DISPLAY = "ht_transit_display"
    const val EXTRA_WALK = "ht_transit_walk"

    const val PREFS_NAME = "transit_prefs"
    const val KEY_ENABLED = "enabled"
    const val KEY_WAIT_COUNTDOWN = "wait_countdown"
    const val KEY_TAKEOVER_HMC = "takeover_hmc"
    const val KEY_MOCK_LOC_DEBUG = "mock_loc_debug"
    const val KEY_REAR_CARD = "rear_card"
}
