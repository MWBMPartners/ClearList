package com.mwbm.clearlist.shell

import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.core.network.AccountState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The saved style and Light & Dark become the design system's theme (ClearlistApp.swift:89-95), and the gate (:185-205). */
class ThemeChoiceTest {
    @Test
    fun `every saved style is the design system's style with the same raw value`() {
        assertEquals(AppStyle.entries.size, ClearlistStyle.entries.size)
        for (style in AppStyle.entries) assertEquals(style.raw, style.clearlistStyle().raw)
        assertEquals(ClearlistStyle.entries.toSet(), AppStyle.entries.map { it.clearlistStyle() }.toSet())
    }

    @Test
    fun `Light and Dark override the system, System follows it`() {
        val native = ClearlistStyle.NATIVE
        assertTrue(ThemeChoice(native, AppColorScheme.SYSTEM).isDark(systemIsDark = true))
        assertFalse(ThemeChoice(native, AppColorScheme.SYSTEM).isDark(systemIsDark = false))
        assertFalse(ThemeChoice(native, AppColorScheme.LIGHT).isDark(systemIsDark = true))
        assertTrue(ThemeChoice(native, AppColorScheme.DARK).isDark(systemIsDark = false))
    }

    @Test
    fun `the theme is read from the settings`() =
        runBlocking {
            val settings = InMemoryAppSettings()
            assertEquals(ThemeChoice(ClearlistStyle.NATIVE, AppColorScheme.SYSTEM), ThemeChoice.of(settings))
            settings.set(AppSetting.APP_STYLE, AppStyle.SOFT)
            settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.DARK)
            assertEquals(ThemeChoice(ClearlistStyle.SOFT, AppColorScheme.DARK), ThemeChoice.of(settings))
        }

    @Test
    fun `the tabs show when signed in or when local-only use was chosen`() {
        val guest = AccountLease("guest")
        val user = AccountLease("user-a")
        assertEquals(Gate.SignIn, Gate.of(AccountState(guest, isAuthenticated = false), skippedAuth = false))
        assertEquals(Gate.Main(guest), Gate.of(AccountState(guest, isAuthenticated = false), skippedAuth = true))
        assertEquals(Gate.Main(user), Gate.of(AccountState(user, isAuthenticated = true), skippedAuth = false))
    }
}
