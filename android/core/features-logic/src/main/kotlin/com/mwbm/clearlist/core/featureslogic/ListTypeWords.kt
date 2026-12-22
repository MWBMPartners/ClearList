package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListType

/**
 * How people speak of what goes in each built-in kind of list, in the app's language, for [ListPurpose.profile]'s `kindWords`.
 * A kind helps a list along and never decides where something goes. iOS UtilitiesListTypeWords.swift, with the same answers on
 * ios/ClearlistTests/ListPurposeVectors.json.
 */
public val ListType.everydayWords: String
    get() =
        when (this) {
            ListType.GROCERY -> "grocery food drink shopping supermarket household pantry"
            ListType.TODO -> "task job chore errand reminder"
            ListType.PACKING -> "packing luggage suitcase travel holiday"
            ListType.GIFT -> "gift present birthday"
            ListType.GENERAL -> ""
        }
