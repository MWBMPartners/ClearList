package com.mwbm.clearlist.widget.today

import com.mwbm.clearlist.widget.SelectListActivity

/**
 * Today's configuration (docs/widgets/DESIGN.md §5.2, iOS `WidgetLookConfigurationIntent`): a style-only chooser, [SelectListActivity]'s
 * screen with the Style row alone (and the Hide switch on a lock screen host). The Smart Inbox widget's is the same.
 */
public class TodayConfigActivity : SelectListActivity()
