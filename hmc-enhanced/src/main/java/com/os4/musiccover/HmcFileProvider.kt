// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
//
// Merge note (HyperChanger): the host already declares an androidx.core.content.FileProvider
// with authority ${applicationId}.modulelogs. The manifest merger keys providers by
// android:name, so two FileProvider nodes with different authorities collapse into one and
// conflict on authorities and FILE_PROVIDER_PATHS. This empty subclass gives HMCE its own
// provider node while preserving FileProvider behaviour and the ${applicationId}.fileprovider
// authority that HMCE code builds with context.packageName + ".fileprovider".
package com.os4.musiccover

import androidx.core.content.FileProvider

class HmcFileProvider : FileProvider()
