package com.niefigger.wptoolkit.generator.warp

import okhttp3.OkHttpClient

// OkHttp 4.12 already attempts routes sequentially. Only available to the
// comparison APK. A request to enable parallel fallback would be unsupported.
internal fun OkHttpClient.Builder.fastFallback(enabled: Boolean): OkHttpClient.Builder =
    apply { require(!enabled) }
