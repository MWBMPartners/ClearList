package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.V2Flags
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Whether ClearList V2's tabs are on (iOS `V2Flags`): the stored switch, in a build that offers it. [isOffered] is false in
 * release builds until the owner approves V2, whatever is stored.
 */
public class V2Switch(
    private val settings: AppSettings,
    public val isOffered: Boolean,
) {
    public val isOn: Boolean get() = V2Flags.isShellOn(settings[AppSetting.V2_SHELL], isOffered)

    public val on: Flow<Boolean> =
        settings.flow(AppSetting.V2_SHELL).map { V2Flags.isShellOn(it, isOffered) }.distinctUntilChanged()
}
