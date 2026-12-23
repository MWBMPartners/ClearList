package com.mwbm.clearlist.feature.bills

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModelStoreOwner
import com.mwbm.clearlist.core.designsystem.component.rememberShowing

/**
 * The store for this showing of a bill screen: its view models live as long as the screen does, and are cleared when it leaves
 * (not on a rotation). A cleared view model stops collecting, so a screen that is gone never takes a refusal.
 */
@Composable
internal fun rememberBillShowing(): ViewModelStoreOwner = rememberShowing("The bill screens need a ViewModelStoreOwner").owner
