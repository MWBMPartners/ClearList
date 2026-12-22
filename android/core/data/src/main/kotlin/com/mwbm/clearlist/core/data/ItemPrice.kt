package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ListItem

/** This row holding [other]'s price and budget amount: how a linked row reads while its item's price is shown or changed. */
public fun ListItem.withPricesOf(other: ListItem): ListItem =
    copy(estimatedPrice = other.estimatedPrice, costMinor = other.costMinor, currency = other.currency)
