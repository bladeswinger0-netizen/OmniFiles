package com.omnifiles.feature.browser

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Remembers how the user likes to browse. Plain SharedPreferences: two tiny values, no need for more. */
@Singleton
class BrowserPrefs @Inject constructor(@ApplicationContext ctx: Context) {
    private val sp = ctx.getSharedPreferences("browser", Context.MODE_PRIVATE)

    var viewMode: ViewMode
        get() = runCatching { ViewMode.valueOf(sp.getString("view", null) ?: "LIST") }.getOrDefault(ViewMode.LIST)
        set(v) = sp.edit().putString("view", v.name).apply()

    var sortBy: SortBy
        get() = runCatching { SortBy.valueOf(sp.getString("sort", null) ?: "NAME") }.getOrDefault(SortBy.NAME)
        set(v) = sp.edit().putString("sort", v.name).apply()
}
