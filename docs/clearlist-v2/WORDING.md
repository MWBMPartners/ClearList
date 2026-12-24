# ClearList V2: new wording to check

Tick each line that is fine. Where a wording isn't right, write the new wording beside it. Android uses the same words, so one change here also applies there.

Source files are in `ios/` (the phone app, the widgets, and the Watch app). Each `[File.swift:line]` is the place in the code where the words live.

## Start here: wording that may not agree with itself

If you only have ten minutes, read this part. Everything after it is the full list, screen by screen.


- **Admin rights:** "admins can always do everything" [ViewsListRulesView.swift:86] and "Only you change the List Rules." [ServicesMembership.swift:404] say different things about who can change the rules.
- **Collected or ticked:** the list rule says "Members can clear ticked items" [ViewsListRulesView.swift:78] and the list says "Cleared {number} ticked items" [ViewsListDetailView.swift:1759], while the button is "Clear {number} Collected" [ViewsListDetailView.swift:712, not itself marked].
- **Delete or remove:** "Only admins can delete items others added." [ModelsItemRules.swift:207] and "only admins remove items" [ModelsItemRules.swift:43].
- **Hand over ownership:** "hand over ownership" [ServicesMembership.swift:410] and "Transfer the folder instead." [ServicesMembership.swift:238].
- **Notifications off, three phrasings:** "so it won't ring." [ViewsHomeAsk.swift:174], "so this won't arrive." [ViewsWhenWhere.swift:107] and "so reminders won't arrive." [ViewsWhenWhere.swift:309].
- **Snooze options named differently:** "In 1 Hour" / "Tomorrow" in the app [ViewsWhenWhere.swift:162] and "Snooze 1 Hour" / "Remind Me Tomorrow" on the notification [ServicesWhenWhere.swift:396–397].
- **Capitals differ:** "New Folder" [ViewsNewGroupSheet.swift:94] / "New folder" [ViewsNewGroupSheet.swift:85]; "Ticks to approve" [ViewsPendingTicksSheet.swift:136] / "Ticks to Approve" [UtilitiesHomeCardText.swift:35].
- **Cancel by, three forms:** "Cancel By" [ViewsCancelByRow.swift:129], "Cancel by" [UtilitiesItemDetailText.swift:108], "Cancel-by Date" [ViewsCancelByRow.swift:25].
- **Phone Calendar, two capitals:** "Phone calendar" [UtilitiesInboxDestination.swift:233] and "Phone Calendar" [ViewsInboxDestination.swift:307].
- **"Kept for later" vs "Keep for Later":** the list name [ServicesInboxItemActions.swift:194, UtilitiesInboxDestination.swift:237] and the button [ViewsInboxItemPlaces.swift:82].
- **Full stop differs:** "You started here." / "Your rule." [UtilitiesInboxDestination.swift:264–265] and "You started here" / "Your rule" [ViewsInboxItemPlaces.swift:136–137].
- **Reason worded two ways:** "It belongs with something you saved here." [UtilitiesInboxDestination.swift:266] and "It belongs with something here" [ViewsInboxItemPlaces.swift:138].
- **Device named two ways:** "this iPhone" [ViewsInboxLearned.swift:85] and "this phone" [ViewsSmartCapture.swift:266].
- **Smart filing capitals:** "Smart filing" [ViewsSmartCapture.swift:197] and "Smart Filing" [ViewsInboxSettingsSection.swift:44].
- **Meal plan called "plan" and "project":** "You can only view this plan." [ServicesRecipeSharing.swift:131] and "You can't do this on this plan." [ServicesRecipeSharing.swift:133], against "Edit Project…" [ViewsMealPlanPage.swift:199] and "Everyone on this project sees the steps and ingredients." [UtilitiesCookSession.swift:421].
- **Ticking a task:** "Collect" / "Uncollect" [ViewsProjectPage.swift:324] while the count reads "{done} of {total} done" [ViewsProjectPage.swift:234].
- **Trip ideas named two ways:** "Saved places" / "Show All {count} Places" [ViewsTripHubSection.swift:344, 362] and "Add an Idea" [ViewsTripHubSection.swift:368], "Ideas" [ViewsTripCopySheet.swift:40].
- **Copy a trip, three forms:** "Copy This Trip" [ViewsTripHubSection.swift:389], "Copy Trip" [ViewsTripCopySheet.swift:79], "Copy this trip for next time" [UtilitiesTripHubText.swift:67].
- **Declined change:** "Kept as it was" [UtilitiesTripHubText.swift:227] against the button "Keep as It Is" [ViewsBookingChangeSheet.swift:231].

## Home and lists

### Home

- [ ] "Home" [ViewsDashboardView.swift:66]
- [ ] "Inbox" [ViewsDashboardView.swift:441]
- [ ] "Settings" [ViewsDashboardView.swift:479]
- [ ] "Add or ask anything…" — hint in the quick add box [ViewsDashboardView.swift:253]
- [ ] "Add or ask anything" — VoiceOver name of the box [ViewsDashboardView.swift:253]
- [ ] "Ask" — button that appears once you type [ViewsHomeView.swift:1837]
- [ ] "Ask ClearList" — VoiceOver name of the Ask button [ViewsHomeView.swift:1837]
- [ ] "Needs attention: {titles}" — VoiceOver announces a new urgent card [ViewsDashboardView.swift:158]
- [ ] "Needs Attention" — section [UtilitiesHomeCardText.swift:14]
- [ ] "Today" — section [UtilitiesHomeCardText.swift:15]
- [ ] "Pinned" — section [UtilitiesHomeCardText.swift:16]
- [ ] "Active Plans" — section [UtilitiesHomeCardText.swift:17]
- [ ] "Suggestions" — section [UtilitiesHomeCardText.swift:18]
- [ ] "Recent" — replaces "Pinned" when no list is pinned [ViewsDashboardView.swift:303]
- [ ] "{number} more" [ViewsDashboardView.swift:300]
- [ ] "{number} more in {section}" — VoiceOver [ViewsDashboardView.swift:308]
- [ ] "Private. Things kept: {number}" — under the private kept list [ViewsDashboardView.swift:231]
- [ ] "Nothing needs you" — empty Home [ViewsDashboardView.swift:353]
- [ ] "Pinned lists, plans and anything due will show here." [ViewsDashboardView.swift:354]
- [ ] "Go to Lists" [ViewsDashboardView.swift:356]
- [ ] "List Not Available" [ViewsDashboardView.swift:372]
- [ ] "It was deleted, archived or is no longer shared with you." [ViewsDashboardView.swift:373]
- [ ] "Customise Home" [ViewsDashboardView.swift:194]

#### Home card titles and lines

- [ ] "Decide about {name}" — booking near its cancel-by date [UtilitiesHomeCardText.swift:108]
- [ ] "1 item has nobody assigned" / "{number} items have nobody assigned" [UtilitiesHomeCardText.swift:109]
- [ ] "Shop for tomorrow's meals" [UtilitiesHomeCardText.swift:110]
- [ ] "{name} overlaps {other name}" [UtilitiesHomeCardText.swift:111]
- [ ] "1 tick to approve" / "{number} ticks to approve" [UtilitiesHomeCardText.swift:112]
- [ ] "1 item to review" / "{number} items to review" — Smart Inbox card [UtilitiesHomeCardText.swift:113]
- [ ] "Pack for {name}" [UtilitiesHomeCardText.swift:114]
- [ ] "{name} may be running low" — also on a grocery list [UtilitiesHomeCardText.swift:115]
- [ ] "Cook {name} again?" [UtilitiesHomeCardText.swift:116]
- [ ] "{name} · Due within 3 days" [UtilitiesHomeCardText.swift:125]
- [ ] "{number} still to tick · {name}" [UtilitiesHomeCardText.swift:127]
- [ ] "Smart Inbox" [UtilitiesHomeCardText.swift:132]
- [ ] "Over budget" [UtilitiesHomeCardText.swift:133]
- [ ] "Today" [UtilitiesHomeCardText.swift:135]
- [ ] "{list} · Due today" [UtilitiesHomeCardText.swift:136]
- [ ] "{number} for you" [UtilitiesHomeCardText.swift:137]
- [ ] "Under way" — trip already started [UtilitiesHomeCardText.swift:139]
- [ ] "{number} left to pack · {when it starts}" [UtilitiesHomeCardText.swift:141]
- [ ] "Based on your usual shopping pattern" [UtilitiesHomeCardText.swift:142]
- [ ] "Last cooked {age}" [UtilitiesHomeCardText.swift:143]
- [ ] "{done} of {total} done" [UtilitiesHomeCardText.swift:149]
- [ ] "Next: {step}" [UtilitiesHomeCardText.swift:157]
- [ ] "Next: decide about {booking}" (or "this booking") [UtilitiesHomeCardText.swift:158]
- [ ] "Next: finish {booking}" (or "this booking") [UtilitiesHomeCardText.swift:159]
- [ ] "Next: check overlapping plans" [UtilitiesHomeCardText.swift:160]
- [ ] "Next: add a first plan" [UtilitiesHomeCardText.swift:161]
- [ ] "Next: finish packing" [UtilitiesHomeCardText.swift:162]
- [ ] "Next: add the trip's dates" [UtilitiesHomeCardText.swift:163]
- [ ] "Breakfast" / "Lunch" / "Dinner" / "Snack" / "Meal" [UtilitiesHomeCardText.swift:170]
- [ ] "Today" / "Tomorrow" / "In {number} days" [UtilitiesHomeCardText.swift:180]
- [ ] "Starts today" / "Starts tomorrow" / "Starts in {number} days" [UtilitiesHomeCardText.swift:188]
- [ ] "Due yesterday" / "Due {number} days ago" [UtilitiesHomeCardText.swift:196]

#### Home card menu and "Why Am I Seeing This?"

- [ ] "Hide Until Tomorrow" [ViewsDashboardView.swift:561]
- [ ] "Stop Showing {card type}" [ViewsDashboardView.swift:562]
- [ ] "Why Am I Seeing This?" [ViewsDashboardView.swift:564]
- [ ] "More for {card title}" — VoiceOver [ViewsDashboardView.swift:572]
- [ ] "Add {item} to {list}" — VoiceOver on a suggestion's Add [ViewsDashboardView.swift:549]
- [ ] "This booking's cancel-by date is within 3 days." [UtilitiesHomeCardText.swift:54]
- [ ] "This shared list has unticked items due within 3 days that nobody is assigned to." [UtilitiesHomeCardText.swift:55]
- [ ] "This meal is planned for today." [UtilitiesHomeCardText.swift:56]
- [ ] "This project has tasks left to do." [UtilitiesHomeCardText.swift:57]
- [ ] "This meal plan has meals planned today or later." [UtilitiesHomeCardText.swift:58]
- [ ] "A meal is planned for tomorrow, and this plan's shopping isn't all ticked." [UtilitiesHomeCardText.swift:59]
- [ ] "Two plans on the same day of this trip have times that overlap." [UtilitiesHomeCardText.swift:60]
- [ ] "This item's due date has passed and it isn't ticked." [UtilitiesHomeCardText.swift:61]
- [ ] "You approve ticks on this list, and someone is waiting." [UtilitiesHomeCardText.swift:62]
- [ ] "Smart Inbox needs your answer before it can file these." [UtilitiesHomeCardText.swift:63]
- [ ] "This list's estimated total is more than its budget." [UtilitiesHomeCardText.swift:64]
- [ ] "This is the next timed plan on your trip." [UtilitiesHomeCardText.swift:65]
- [ ] "This list's date is today." [UtilitiesHomeCardText.swift:66]
- [ ] "This item is due today." [UtilitiesHomeCardText.swift:67]
- [ ] "These items are assigned to you." [UtilitiesHomeCardText.swift:68]
- [ ] "You pinned this list." [UtilitiesHomeCardText.swift:69]
- [ ] "You haven't pinned any lists, so Home shows the ones you use most." [UtilitiesHomeCardText.swift:70]
- [ ] "This trip is under way or starts within 30 days." [UtilitiesHomeCardText.swift:71]
- [ ] "This list's date is within 30 days." [UtilitiesHomeCardText.swift:72]
- [ ] "This trip starts within 3 days and there is packing left." [UtilitiesHomeCardText.swift:73]
- [ ] "You usually tick this off at a steady interval, and it's been at least that long. ClearList can't see what you have at home." [UtilitiesHomeCardText.swift:74]
- [ ] "You cooked this a while ago and haven't planned it since." [UtilitiesHomeCardText.swift:75]

#### Customise Home

- [ ] "Customise Home" [ViewsDashboardView.swift:628]
- [ ] "Show on Home" [ViewsDashboardView.swift:599]
- [ ] "Home is worked out on this device from your own lists. It doesn't use AI." [ViewsDashboardView.swift:601]
- [ ] "Stopped" — heading over card types you turned off [ViewsDashboardView.swift:615]
- [ ] "Show Again" [ViewsDashboardView.swift:609]
- [ ] "Reset Home" [ViewsDashboardView.swift:620]
- [ ] "Shows every section again, and anything you dismissed or stopped." [ViewsDashboardView.swift:623]
- [ ] "Cancel-by Dates" [UtilitiesHomeCardText.swift:27]
- [ ] "Unassigned Items" [UtilitiesHomeCardText.swift:28]
- [ ] "Today's Meals" [UtilitiesHomeCardText.swift:29]
- [ ] "Projects" [UtilitiesHomeCardText.swift:30]
- [ ] "Meal Plans" [UtilitiesHomeCardText.swift:31]
- [ ] "Meal Shopping" [UtilitiesHomeCardText.swift:32]
- [ ] "Overlapping Plans" [UtilitiesHomeCardText.swift:33]
- [ ] "Overdue Items" [UtilitiesHomeCardText.swift:34]
- [ ] "Ticks to Approve" [UtilitiesHomeCardText.swift:35]
- [ ] "Inbox Reviews" [UtilitiesHomeCardText.swift:36]
- [ ] "Lists over Budget" [UtilitiesHomeCardText.swift:37]
- [ ] "Next Plan" [UtilitiesHomeCardText.swift:38]
- [ ] "Events Today" [UtilitiesHomeCardText.swift:39]
- [ ] "Items Due Today" [UtilitiesHomeCardText.swift:40]
- [ ] "Items for You" [UtilitiesHomeCardText.swift:41]
- [ ] "Pinned Lists" [UtilitiesHomeCardText.swift:42]
- [ ] "Recent Lists" [UtilitiesHomeCardText.swift:43]
- [ ] "Trips" [UtilitiesHomeCardText.swift:44]
- [ ] "Upcoming Events" [UtilitiesHomeCardText.swift:45]
- [ ] "Packing" [UtilitiesHomeCardText.swift:46]
- [ ] "Running Low" [UtilitiesHomeCardText.swift:47]
- [ ] "Cook It Again" [UtilitiesHomeCardText.swift:48]

#### Ask ClearList reply card (on Home)

- [ ] "Add as Item" [ViewsHomeAsk.swift:67]
- [ ] "Opened" — card title after a command opened a list [ViewsHomeAsk.swift:131]
- [ ] "Notifications are off for ClearList, so it won't ring." [ViewsHomeAsk.swift:174]

#### Voice input (quick add microphone)

- [ ] "Add by voice" — VoiceOver [ViewsComponentsDictationButton.swift:50]
- [ ] "Stop voice input" — VoiceOver while recording [ViewsComponentsDictationButton.swift:50]
- [ ] "Microphone Access Required" [ViewsComponentsDictationButton.swift:61]
- [ ] "Open Settings" [ViewsComponentsDictationButton.swift:62]
- [ ] "Allow microphone access in Settings to add items by voice." [ViewsComponentsDictationButton.swift:67]

### List page

- [ ] "View insights" — on the budget card [ViewsListDetailView.swift:903]
- [ ] "Passed or Expired ({number})" — section [ViewsListDetailView.swift:1093]
- [ ] "Withdraw Tick" — menu on your tick awaiting approval [ViewsListDetailView.swift:1254]
- [ ] "What This List Is For" — list menu [ViewsListDetailView.swift:1445]
- [ ] "Done and removed" — list menu, shared lists [ViewsListDetailView.swift:1591]
- [ ] "List Rules" — list menu, shared lists [ViewsListDetailView.swift:1591]
- [ ] "Cleared {number} ticked item" / "Cleared {number} ticked items" — Undo message [ViewsListDetailView.swift:1759]
- [ ] "Only admins can add items to this list." — replaces the add bar [ModelsItemRules.swift:208] (also [ViewsListDetailView.swift:1824])
- [ ] "Not added: only admins add items to this list." — after the server refused your item [ModelsGroups.swift:364]
- [ ] "Add {item} to {list}" — VoiceOver, running-low suggestion [ViewsRunningLowHints.swift:52]
- [ ] "Dismiss {item} suggestion" — VoiceOver [ViewsRunningLowHints.swift:62]
- [ ] "Added {item} to {list}" — VoiceOver announcement [ViewsRunningLowHints.swift:88]

### Clear collected confirmation

- [ ] "They're removed for everyone on this list. Items still to get stay put." (+ " This is a project: they also leave its progress." on a project) — shared list [ViewsListDetailView.swift:727]
- [ ] "They're removed from this list. Items still to get stay put." (+ " This is a project: they also leave its progress." on a project) [ViewsListDetailView.swift:728]
- [ ] "Items you still need stay on the list. This is a project: ticked tasks also leave its progress." — asked from the Lists screen, project [ViewsListRowActions.swift:299]
- [ ] "Items you still need stay on the list." — same, not a project [ViewsListRowActions.swift:300]

### Details menu on a list

- [ ] "Details" [ViewsListDetailsMenu.swift:53]
- [ ] "Show on Rows" [ViewsListDetailsMenu.swift:19]
- [ ] "Sort by Detail" [ViewsListDetailsMenu.swift:26]
- [ ] "List Order" [ViewsListDetailsMenu.swift:27]
- [ ] "Reverse Order" [ViewsListDetailsMenu.swift:32]
- [ ] "Filter" [ViewsListDetailsMenu.swift:34]
- [ ] "Show as Usual" [ViewsListDetailsMenu.swift:46]
- [ ] "Status" [ViewsListDetailsMenu.swift:59]
- [ ] "Date" [ViewsListDetailsMenu.swift:59]

### What this list is for

- [ ] "What this list is for" — title and VoiceOver name [ViewsListPurpose.swift:104]
- [ ] "For example: places to eat in Lisbon" [ViewsListPurpose.swift:62]
- [ ] "Suggested from what’s in the list" [ViewsListPurpose.swift:70]
- [ ] "Written for this list" — shared list [ViewsListPurpose.swift:70]
- [ ] "Written by you" [ViewsListPurpose.swift:70]
- [ ] "Uses this as what the list is for" — VoiceOver hint [ViewsListPurpose.swift:88]
- [ ] "Used on this iPhone to suggest where new things go. Everyone on the list can read it." [ViewsListPurpose.swift:95]
- [ ] "Used on this iPhone to suggest where new things go." [ViewsListPurpose.swift:95]

### Kept for later list (moving items out of a list)

- [ ] "Suggested" [ViewsListPurpose.swift:276]
- [ ] "These all seem to be about {topic}. Put them in a list of their own?" [ViewsListPurpose.swift:279]
- [ ] "Name" [ViewsListPurpose.swift:282]
- [ ] "Name of the new list" — VoiceOver [ViewsListPurpose.swift:285]
- [ ] "Leave out {item}" — VoiceOver [ViewsListPurpose.swift:295]
- [ ] "Make List" [ViewsListPurpose.swift:312]
- [ ] "Not Now" [ViewsListPurpose.swift:317]
- [ ] "Moved to {list}" [ViewsListPurpose.swift:252]
- [ ] "Moved to {list}. Undo available." — VoiceOver [ViewsListPurpose.swift:165]
- [ ] "Made {list}. Undo available." — VoiceOver [ViewsListPurpose.swift:219]
- [ ] "Move to {list}" — suggested move [ViewsListPurpose.swift:352]
- [ ] "Suggested: move {item} to {list}" — VoiceOver [ViewsListPurpose.swift:357]
- [ ] "{list} (shared)" [ViewsListPurpose.swift:354]
- [ ] "Move…" [ViewsListPurpose.swift:367]
- [ ] "Move {item}" — VoiceOver [ViewsListPurpose.swift:372]

### Date Reminders (for a whole list)

- [ ] "Date Reminders" [ViewsWhenWhere.swift:349]
- [ ] "Remind Me About Dates" [ViewsWhenWhere.swift:302]
- [ ] "For items on this list with a date. Only for you, on this iPhone. An item can have its own setting." [ViewsWhenWhere.swift:305]
- [ ] "Notifications are off for ClearList, so reminders won't arrive." [ViewsWhenWhere.swift:310]
- [ ] "Open Settings" [ViewsWhenWhere.swift:311]
- [ ] "Which Dates" [ViewsWhenWhere.swift:316]
- [ ] "Follow-ups" [ViewsWhenWhere.swift:327]
- [ ] "None" / "Once More" / "Twice More" [ViewsWhenWhere.swift:327]
- [ ] "Quiet Hours" [ViewsWhenWhere.swift:332]
- [ ] "From" / "Until" [ViewsWhenWhere.swift:335]

### Archive

- [ ] "Archived folder" [ViewsArchivedListsView.swift:95]
- [ ] "Archived {how long ago}" [ViewsArchivedListsView.swift:155]
- [ ] "Comes back with its folder" [ViewsArchivedListsView.swift:155]

### Shopping List sheet (from meals or a recipe)

- [ ] "Shopping List" [ViewsShoppingSheet.swift:116]
- [ ] "List" — picker [ViewsShoppingSheet.swift:84]
- [ ] "New: {name}" [ViewsShoppingSheet.swift:85]
- [ ] "{plan} shopping" / "Shopping" — name of the new list [ViewsShoppingSheet.swift:63]
- [ ] "Others on this list will see these changes, and the recipe's name." [ViewsShoppingSheet.swift:70]
- [ ] "Others on this list will see these changes." [ViewsShoppingSheet.swift:71]
- [ ] "Nothing changes until you tap the button." [ViewsShoppingSheet.swift:96]
- [ ] "Add" — section heading [ViewsShoppingSheet.swift:102]
- [ ] "Change" — section heading [ViewsShoppingSheet.swift:103]
- [ ] "No longer needed" [ViewsShoppingSheet.swift:104]
- [ ] "Already on the list" [ViewsShoppingSheet.swift:105]
- [ ] "Yours, left as they are" [ViewsShoppingSheet.swift:106]
- [ ] "That's too many meals for one list. Choose a shorter week." [ViewsShoppingSheet.swift:109]
- [ ] "Working out the list" — VoiceOver while loading [ViewsShoppingSheet.swift:111]
- [ ] "Make List ({number})" [ViewsShoppingSheet.swift:127]
- [ ] "Update List ({number})" [ViewsShoppingSheet.swift:127]
- [ ] "{old amount} → {new amount}", with "no amount" where one is missing [ViewsShoppingSheet.swift:203]
- [ ] "Meals need {amount}" (or "some") [ViewsShoppingSheet.swift:204]
- [ ] "No meal needs it now" [ViewsShoppingSheet.swift:205]
- [ ] "optional" [ViewsShoppingSheet.swift:207]
- [ ] "cups and spoons assumed" [ViewsShoppingSheet.swift:208]
- [ ] "you took it off before" [ViewsShoppingSheet.swift:209]
- [ ] "for {meal names}" [ViewsShoppingSheet.swift:218]
- [ ] "Not included, as there's no recipe you can open: {meals}." [ViewsShoppingSheet.swift:254]
- [ ] "Used as written, as servings couldn't be worked out: {recipes}." [ViewsShoppingSheet.swift:256]
- [ ] "Recipe" — used when a recipe has no name [ViewsShoppingSheet.swift:259]
- [ ] "Dietary and allergen information is unknown for: {recipes}." [ViewsShoppingSheet.swift:267]
- [ ] "Good to know" [ViewsShoppingSheet.swift:278]
- [ ] "Nothing was added. {error}" [ViewsShoppingSheet.swift:294]

### Hints on recipes and the week's plan

- [ ] "Estimated cost" [ViewsKitchenHints.swift:29]
- [ ] "About {amount}" [ViewsKitchenHints.swift:21]
- [ ] "{number} of {total} ingredients have a price on your receipts, one of each as last paid. Oldest price from {age}." [ViewsKitchenHints.swift:36]
- [ ] "Use up what you bought" [ViewsKitchenHints.swift:64]
- [ ] "{recipe} · on this week's plan" [ViewsKitchenHints.swift:52]

### Shopping progress on the Lock Screen

- [ ] "{number} left" — becomes "Done" when everything is collected [ModelsShoppingActivity.swift:122]

### Lists the AI may see (A13)

The phone's own setting, the switch and its notice, Private Lists, what a list is for, the one suggestion and Ask ClearList.

- [ ] "Let the AI See My Lists" [ServicesListAbout.swift:813]
- [ ] "Let the AI See Your Lists?" [ServicesListAbout.swift:814]
- [ ] "To suggest the right list, ClearList shares the names of your lists, and a few words on what each is for, with Anthropic, our AI provider, when it reads something you capture. " [ServicesListAbout.swift:815]
- [ ] "To learn what a list is for, it also sends the list's name and up to 12 of its item names once, and again if you rename it. " [ServicesListAbout.swift:817]
- [ ] "Shared lists and lists that look sensitive start as Private. Lists you mark Private are left out, and so are lists kept only on this phone. What they say may be shared with Anthropic, including any health or other sensitive details. By continuing, you consent to this. You can turn it off here at any time, and what was learned is then removed." [ServicesListAbout.swift:818]
- [ ] "Continue" [ServicesListAbout.swift:823]
- [ ] "Off by default. Turn it on so ClearList can suggest the right list for what you capture." [ServicesListAbout.swift:824]
- [ ] "ClearList can't be reached. Check your connection." [ServicesListAbout.swift:825]
- [ ] "This was turned off, because your agreement is no longer in place. What was learned was removed." [ServicesListAbout.swift:826]
- [ ] "This replaces an earlier setting, so it is off until you turn it on. What was learned was removed." [ServicesListAbout.swift:827]
- [ ] "Try Again" [ServicesListAbout.swift:828]
- [ ] "Learn My Lists on This iPhone" [ServicesListAbout.swift:831]
- [ ] "Done on this iPhone. Nothing is sent." [ServicesListAbout.swift:832]
- [ ] "Off. Your iPhone can learn what your lists are for without sending anything." [ServicesListAbout.swift:833]
- [ ] "Apple Intelligence is still getting ready. Then this is done on your iPhone, without sending anything." [ServicesListAbout.swift:834]
- [ ] "If you turn on Apple Intelligence in the Settings app, your iPhone can learn what your lists are for without sending anything." [ServicesListAbout.swift:835]
- [ ] "Private Lists" [ServicesListAbout.swift:747]
- [ ] "Private" [ServicesListAbout.swift:818]
- [ ] "A private list's name and items are left out when the AI suggests a list. It still gets suggestions from what you file there, worked out on this iPhone." [ServicesListAbout.swift:840]
- [ ] "Private" [ServicesListAbout.swift:818]
- [ ] "Unlock" [ServicesListAbout.swift:842]
- [ ] "Couldn't save, so this list isn't locked yet. ClearList tries again." [ServicesListAbout.swift:843]
- [ ] "Couldn't save, so this list is still private. ClearList tries again." [ServicesListAbout.swift:844]
- [ ] "Let the AI See “{name}”?" [ServicesListAbout.swift:846]
- [ ] "Its name, a few words on what it is for and up to 12 of its item names may be shared with Anthropic" [ServicesListAbout.swift:850]
- [ ] "Its name and a few words on what it is for may be shared with Anthropic" [ServicesListAbout.swift:851]
- [ ] "Other people's words are on this list too. " [ServicesListAbout.swift:853]
- [ ] "It looks like it is about health, identity, bank or legal matters. " [ServicesListAbout.swift:854]
- [ ] ", including any health or other sensitive details." [ServicesListAbout.swift:818]
- [ ] "Private because it is shared with other people." [ServicesListAbout.swift:860]
- [ ] "Private because it looks sensitive: health, identity, bank or legal matters." [ServicesListAbout.swift:861]
- [ ] "Someone renamed this list, so it's private again." [ServicesListAbout.swift:862]
- [ ] "Private because it is kept only on this phone. It stays private." [ServicesListAbout.swift:863]
- [ ] "You made this private." [ServicesListAbout.swift:864]
- [ ] "The AI can see this list's name and what it is for." [ServicesListAbout.swift:865]
- [ ] "You let the AI see this one." [ServicesListAbout.swift:866]
- [ ] "Choose What Stays Private" [ServicesListAbout.swift:871]
- [ ] "Lists marked Private are left out. The names of your other lists are shared when you tap Done." [ServicesListAbout.swift:872]
- [ ] "Done" [ServicesListAbout.swift:832]
- [ ] "On. Nothing is shared until you tap Done." [ServicesListAbout.swift:874]
- [ ] "What This List Is For" [ServicesListAbout.swift:877]
- [ ] "Say It in Your Words" [ServicesListAbout.swift:878]
- [ ] "Remove" [ServicesListAbout.swift:879]
- [ ] "Used to suggest where new things go. It may be shared with Anthropic with this list's name." [ServicesListAbout.swift:882]
- [ ] " Everyone on the list can read it." [ServicesListAbout.swift:883]
- [ ] "Suggested" [ServicesListAbout.swift:887]
- [ ] "ClearList can suggest the right list more often if the AI can see your list names. You choose which lists stay private." [ServicesListAbout.swift:888]
- [ ] "See What's Shared" [ServicesListAbout.swift:889]
- [ ] "Dismiss" [ServicesListAbout.swift:890]
- [ ] "That list is private. Choose it to include it." [ServicesListAbout.swift:893]
- [ ] "Reading your lists…" [ServicesListAbout.swift:898]
- [ ] "ClearList couldn't be reached, so this stays off. Check your connection and try again." [ServicesListAbout.swift:903]
- [ ] "Update ClearList to turn this on." [ServicesListAbout.swift:904]
- [ ] "This isn't available on your account yet." [ServicesListAbout.swift:905]
- [ ] "ClearList couldn't turn this on. Try again." [ServicesListAbout.swift:906]
- [ ] "On. ClearList couldn't reach the server, so your latest changes aren't saved yet." [ServicesListAbout.swift:915]
- [ ] "The AI can see 1 list." [ServicesListAbout.swift:916]
- [ ] "The AI can see {number} lists." [ServicesListAbout.swift:865]
- [ ] "On. The AI can see {number} lists. {number} are private." / "1 is private." [ServicesListAbout.swift:866]
- [ ] " Reading your lists…" [ServicesListAbout.swift:918]
- [ ] " This month's readings are used up. The rest are read later." [ServicesListAbout.swift:920]
- [ ] " AI reading is paused. ClearList tries again another day." [ServicesListAbout.swift:921]
- [ ] " Reading isn't available just now." [ServicesListAbout.swift:922]
- [ ] " Some lists couldn't be read. ClearList tries again another day." [ServicesListAbout.swift:923]
- [ ] "Nothing learned yet." [ServicesListAbout.swift:929]
- [ ] "Learned what 1 list is for." [ServicesListAbout.swift:929]
- [ ] "Learned what {number} lists are for." [ServicesListAbout.swift:929]
- [ ] " More to read: {number}." [ServicesListAbout.swift:930]
- [ ] "What Your Lists Are For" [ViewsListAbout.swift:356]
- [ ] "Remove “{word}”" [ViewsListAbout.swift:341]
- [ ] "Remove All of These" [ViewsListAbout.swift:343]
- [ ] "Remove All" [ViewsListAbout.swift:351]
- [ ] "Remove words for {name}" [ViewsListAbout.swift:347]
- [ ] "Learned on this iPhone from what's on your lists. These words only help suggest a list, and yours count for more. Words you remove don't come back." [ViewsListAbout.swift:359]

### Learned Rules: What Your Lists Are For

- [ ] "What Your Lists Are For" [ViewsListAbout.swift:356]
- [ ] "Learned by reading your lists. These words only help suggest a list, and yours count for more. Lists you remove words from aren't read again." [ViewsListAbout.swift:360]
- [ ] "Remove “{word}”" [ViewsListAbout.swift:341]
- [ ] "Remove All of These" [ViewsListAbout.swift:343]
- [ ] "Remove words for {list}" — VoiceOver [ViewsListAbout.swift:347]
- [ ] "Remove All" [ViewsListAbout.swift:343]

### Sharing and sync errors

- [ ] "This list is private, so it can't be shared. Move the item to another list first." [ServicesSharedListSyncEngine.swift:60]
- [ ] "Projects can't be shared or synced yet. Update ClearList and try again later." [ServicesSupabaseManager.swift:929]

## Lists: filters, not used lately, suggested folders

### Filter row

- [ ] "All" — filter name [UtilitiesListTidy.swift:19]
- [ ] "Shared" — filter name [UtilitiesListTidy.swift:20]
- [ ] "Groceries" — filter name [UtilitiesListTidy.swift:21]
- [ ] "To-Do" — filter name [UtilitiesListTidy.swift:22]
- [ ] "Packing" — filter name [UtilitiesListTidy.swift:23]
- [ ] "Gifts" — filter name [UtilitiesListTidy.swift:24]
- [ ] "Trips" — filter name [UtilitiesListTidy.swift:25]
- [ ] "Projects" — filter name [UtilitiesListTidy.swift:26]
- [ ] "Other" — filter name [UtilitiesListTidy.swift:27]

### Not Used Lately

- [ ] "Not Used Lately ({number})" — section heading [ViewsListTidy.swift:114]
- [ ] "Lists you haven't opened or changed for 30 days" — VoiceOver hint [ViewsListTidy.swift:129]

### Folder suggestions

- [ ] "Put {list} in a “{folder}” folder?" — confirmation, when there is no such folder yet; {list} is “{name}” or "{number} lists" [ViewsListTidy.swift:156]
- [ ] "Move {list} to {folder}?" — confirmation, when the folder exists; {list} as above [ViewsListTidy.swift:156]
- [ ] "Make Folder" — button, when there is no such folder yet [ViewsListTidy.swift:178]
- [ ] "Move" — button, when the folder exists [ViewsListTidy.swift:178]
- [ ] "Not Now" — dismisses the suggestion [ViewsListTidy.swift:189]
- [ ] "Moved to {folder}" — after moving one list [ViewsListTidy.swift:226]
- [ ] "{number} lists are now in {folder}" — after moving several lists [ViewsListTidy.swift:226]
- [ ] "{message}. Undo available." — VoiceOver after a move [ViewsListTidy.swift:229]

### Empty state (every list is in a folder)

- [ ] "All Your Lists Are in Folders" [ViewsHomeView.swift:1920]
- [ ] "Open the Folders tab to see them, or make a new list here." [ViewsHomeView.swift:1925]

## Folders and people

### Folders tab

- [ ] "Folders" — tab name [UtilitiesShellTab.swift:25]
- [ ] "Folders" — title [ViewsGroupsHomeView.swift:96]
- [ ] "New Folder" — toolbar button [ViewsGroupsHomeView.swift:148]
- [ ] "New Folder" — button on the empty state [ViewsGroupsHomeView.swift:257]
- [ ] "New Project" — only with Smart Features on [ViewsGroupsHomeView.swift:107]
- [ ] "Projects" [ViewsGroupsHomeView.swift:83]
- [ ] "{number of lists} · {number} left" [ViewsGroupsHomeView.swift:179]
- [ ] "1 person" / "{number} people" — VoiceOver [ViewsGroupsHomeView.swift:203]
- [ ] "More for {group}" — VoiceOver [ViewsGroupsHomeView.swift:220]
- [ ] "{project type} · {done} of {total} done" [ViewsGroupsHomeView.swift:228]
- [ ] "No Folders Yet" [ViewsGroupsHomeView.swift:252]
- [ ] "Keep lists that belong together in one place. A folder is only yours until you share it." [ViewsGroupsHomeView.swift:254]
- [ ] "List Not Available" [ViewsGroupsHomeView.swift:113]
- [ ] "It was deleted, archived or is no longer shared with you." [ViewsGroupsHomeView.swift:114]

### Invitations (on the Folders tab)

- [ ] "Invitations" [ViewsInvitationsSection.swift:46]
- [ ] "Invitation waiting" — when the list isn't known yet [ViewsInvitationsSection.swift:67]
- [ ] "You opened an invite link and haven't joined yet." [ViewsInvitationsSection.swift:70]
- [ ] "You opened an invite link. Sign in to join." [ViewsInvitationsSection.swift:70]
- [ ] "Nobody has used the invite link yet. It runs out within 2 days." [ViewsInvitationsSection.swift:71]
- [ ] "The invite link ran out before anyone used it." [ViewsInvitationsSection.swift:72]
- [ ] "Dismiss invitation for {name}" — VoiceOver [ViewsInvitationsSection.swift:106]

### Folder menu and its prompts

- [ ] "Change Colour…" [ViewsGroupActions.swift:35]
- [ ] "Rename…" [ViewsGroupActions.swift:36]
- [ ] "People and Sharing" / "Share Folder" [ViewsGroupActions.swift:37]
- [ ] "Archive…" [ViewsGroupActions.swift:38]
- [ ] "Leave Folder…" [ViewsGroupActions.swift:39]
- [ ] "Delete…" [ViewsGroupActions.swift:40]
- [ ] "Colour" — title of the colour sheet [ViewsGroupActions.swift:253]
- [ ] "Rename Folder" [ViewsGroupActions.swift:95]
- [ ] "Folder name" — text field [ViewsGroupActions.swift:96]
- [ ] "Archive “{group}”?" [ViewsGroupActions.swift:114]
- [ ] "Its lists go to the Archive with it and come back when you restore it. Nothing is deleted." (+ " This is only for you: everyone else keeps using the folder." if shared) [UtilitiesGroupActions.swift:29]
- [ ] "Leave “{group}”?" [ViewsGroupActions.swift:127]
- [ ] "Leave Folder" [ViewsGroupActions.swift:128]
- [ ] "The folder and the lists you have through it are removed from this device. Lists shared with you on their own stay. Everyone else keeps them all." — member leaving [UtilitiesGroupActions.swift:34]
- [ ] "{name} will become the owner. The folder and its lists are removed from this device, and everyone else keeps them. Invite links you've sent will stop working." — owner leaving [UtilitiesGroupActions.swift:36]
- [ ] "Someone" — used when the next owner's name is unknown [ViewsGroupActions.swift:212]
- [ ] "Delete “{group}”?" — you are its only person [ViewsGroupActions.swift:139]
- [ ] "Delete Folder, Keep Lists" [ViewsGroupActions.swift:141]
- [ ] "Delete Folder and Its {number} List" / "…Lists" [ViewsGroupActions.swift:144]
- [ ] "You're the only person in this folder, so there is nobody to leave it to. You can delete the folder and keep its lists." [UtilitiesGroupActions.swift:41]
- [ ] "Couldn't Do That" [ViewsGroupActions.swift:151]
- [ ] "Check your connection and try again." [ViewsGroupActions.swift:205]
- [ ] "You own this folder. To stop sharing it, open People and Sharing." [ViewsGroupActions.swift:216]

### Folder page

- [ ] "More for {folder}" — VoiceOver name of the page's menu, the same choices as on the Folders tab [ViewsGroupPage.swift:144]
- [ ] "No lists in this folder yet." [ViewsGroupPage.swift:69]
- [ ] "New List" [ViewsGroupPage.swift:72]
- [ ] "New Project" — only with Smart Features on [ViewsGroupPage.swift:76]
- [ ] "Add Lists…" [ViewsGroupPage.swift:80]
- [ ] "Only You See These Here" — heading over lists only you can see [ViewsGroupPage.swift:93]
- [ ] "People in this folder can't see these. Share a list itself to let them in." [ViewsGroupPage.swift:95]
- [ ] "People and Sharing" / "Share Folder" [ViewsGroupPage.swift:106]
- [ ] "Other items" [ViewsGroupPage.swift:125]

### Choosing what to share (a list inside a folder)

- [ ] "Share {group}" [ViewsGroupPage.swift:250]
- [ ] "Everyone you invite gets every list in the folder, now and later." [ViewsGroupPage.swift:260]
- [ ] "Share this list only" [ViewsGroupPage.swift:262]
- [ ] "They see {list} and nothing else in the folder." [ViewsGroupPage.swift:262]

### New Folder sheet

- [ ] "New Folder" — title [ViewsNewGroupSheet.swift:94]
- [ ] "New folder" — section heading [ViewsNewGroupSheet.swift:85]
- [ ] "Folder name" — text field [ViewsNewGroupSheet.swift:78]
- [ ] "Keep lists that belong together in one place. A folder is only yours until you share it." — when no list is being moved in [ViewsNewGroupSheet.swift:88]
- [ ] "“{list}” goes in it. A folder is only yours until you share it." — when a list is being moved in [ViewsNewGroupSheet.swift:87]
- [ ] "Add lists" [ViewsNewGroupSheet.swift:49]
- [ ] "No lists to add." [ViewsNewGroupSheet.swift:25]

### Move to Folder, remove from a folder, delete a folder

- [ ] "Move to Folder…" — row menu [ViewsListRowActions.swift:160]
- [ ] "Remove from Folder" — row menu [ViewsListRowActions.swift:167]
- [ ] "Move to Folder" — title of the move sheet [ViewsNewGroupSheet.swift:180]
- [ ] "Move “{list}” to" — section heading [ViewsNewGroupSheet.swift:171]
- [ ] "New Folder…" — row in the move sheet [ViewsNewGroupSheet.swift:166]
- [ ] "Everyone in {group} will be able to see and edit this list." (+ " {owner} will own this list. You'll still be able to edit it." when ownership passes) [ModelsGroups.swift:267]
- [ ] "People in {folder} won't see this list. Share the list itself to let them in." — OWNER REVIEW, a folder whose lists are private [ModelsGroups.swift:277]
- [ ] "Remove from Folder?" — dialog title [ViewsListRowActions.swift:303]
- [ ] "Remove from Folder" — button [ViewsListRowActions.swift:304]
- [ ] "People who are only in {group} will lose access." [ModelsGroups.swift:283]

### List Rules

- [ ] "List Rules" [ViewsListRulesView.swift:164]
- [ ] "Following folder rules ({group})" [ViewsListRulesView.swift:102]
- [ ] "Customised for this list. {group} has its own rules." [ViewsListRulesView.swift:103]
- [ ] "Customise for this list" [ViewsListRulesView.swift:46]
- [ ] "Reset to Folder" [ViewsListRulesView.swift:50]
- [ ] "Preset" [ViewsListRulesView.swift:70]
- [ ] "Everyday" [ModelsItemRules.swift:34]
- [ ] "Chores" [ModelsItemRules.swift:35]
- [ ] "Custom" [ModelsItemRules.swift:36]
- [ ] "Everyday: everyone can add, tick and tidy up." [ModelsItemRules.swift:42]
- [ ] "Chores: ticks wait for an admin to approve them, and only admins remove items." [ModelsItemRules.swift:43]
- [ ] "Custom: the switches below, set your own way." [ModelsItemRules.swift:44]
- [ ] "Rules" [ViewsListRulesView.swift:81]
- [ ] "Members can add items" [ViewsListRulesView.swift:75]
- [ ] "Members can tick items off" [ViewsListRulesView.swift:76]
- [ ] "Ticks need an admin's approval" [ViewsListRulesView.swift:77]
- [ ] "Members can clear ticked items" [ViewsListRulesView.swift:78]
- [ ] "Members can delete items they added" [ViewsListRulesView.swift:79]
- [ ] "These apply to members who can edit. Viewers can only look, and admins can always do everything. Removed items go to Done and removed." [ViewsListRulesView.swift:86]
- [ ] "Set by {owner}" — for people who can't change the rules [ViewsListRulesView.swift:88]

### Refusal notes under a list

- [ ] "Only admins can clear items on this list." [ModelsItemRules.swift:209]
- [ ] "Only admins can tick items on this list." [ModelsItemRules.swift:210]
- [ ] "Only admins can cross items out on this list." [ModelsItemRules.swift:211]

### Ticks waiting for approval

- [ ] "1 tick to approve" / "{number} ticks to approve" — banner on the list [ViewsPendingTicksSheet.swift:33]
- [ ] "Ticks to approve" [ViewsPendingTicksSheet.swift:136]
- [ ] "Approve {item}" — VoiceOver [ViewsPendingTicksSheet.swift:83]
- [ ] "Reject {item}" — VoiceOver [ViewsPendingTicksSheet.swift:78]
- [ ] "Approve all" [ViewsPendingTicksSheet.swift:104]
- [ ] "Nothing is waiting." [ViewsPendingTicksSheet.swift:95]
- [ ] "Waiting for approval" / "Waiting for approval · {name}" — under the item [ViewsComponentsItemRow.swift:187]

### Done and removed

- [ ] "Done and removed" [ViewsItemHistoryView.swift:100]
- [ ] "Nothing has been removed lately." [ViewsItemHistoryView.swift:34]
- [ ] "Removed items show here for {number} days." [ViewsItemHistoryView.swift:43]
- [ ] "Items removed so far can't be restored afterwards." — confirming empty history [ViewsItemHistoryView.swift:110]

### Activity feed (each line follows a person's name)

- [ ] "cleared {number} ticked item" / "…items" [ViewsComponentsCollaborationUI.swift:64]
- [ ] "restored {emoji} {item}" [ViewsComponentsCollaborationUI.swift:65]
- [ ] "changed the list rules" [ViewsComponentsCollaborationUI.swift:66]
- [ ] "approved {number} tick" / "…ticks" [ViewsComponentsCollaborationUI.swift:67]
- [ ] "rejected {number} tick" / "…ticks" [ViewsComponentsCollaborationUI.swift:68]
- [ ] "emptied the history" [ViewsComponentsCollaborationUI.swift:69]

### People and Sharing

- [ ] "Code for a Watch" — VoiceOver on the watch button beside an invite [ViewsShareListSheet.swift:419]
- [ ] "Through {group}" — heading over people who come from the group [ViewsShareListSheet.swift:550]
- [ ] "Do It on the Folder" — alert title when the list is in a folder [ViewsShareListSheet.swift:151]
- [ ] "This list is in a folder. To leave, or to hand over ownership or admins, use the folder." [ServicesMembership.swift:410]
- [ ] "Open {group}" [ServicesMembership.swift:411]
- [ ] "This list is in a folder. Leave the folder instead." — alert [ServicesMembership.swift:238]
- [ ] "This list is in a folder. Transfer the folder instead." — alert [ServicesMembership.swift:238]
- [ ] "Make {name} an Admin?" [ServicesMembership.swift:402]
- [ ] "Remove {name} as Admin?" [ServicesMembership.swift:403]
- [ ] "Admins can approve ticks, remove any item and manage members who aren't admins. Only you change the List Rules." [ServicesMembership.swift:404]
- [ ] "They'll also be able to edit." — added for a view-only person [ServicesMembership.swift:405]
- [ ] "They can still add and edit items." [ServicesMembership.swift:406]
- [ ] "Step Down as Admin?" [ServicesMembership.swift:407]
- [ ] "You'll still be able to add and edit items." [ServicesMembership.swift:408]

### Code for a Watch

- [ ] "Code for a Watch" — title [ViewsShareListSheet.swift:1048]
- [ ] "On the Watch, choose Join with a Code and type this." [ViewsShareListSheet.swift:1021]
- [ ] "Code for a Watch, {code, letter by letter}" — VoiceOver [ViewsShareListSheet.swift:1028]
- [ ] "Expires in {time}" [ViewsShareListSheet.swift:1035]
- [ ] "This code has expired." [ViewsShareListSheet.swift:1037]

### Folder error messages (after a refusal)

- [ ] "This isn't available yet. Update ClearList and try again later." [ServicesGroupsAPI.swift:183]
- [ ] "Only admins can do this." [ServicesGroupsAPI.swift:184]
- [ ] "Only the owner can do this." [ServicesGroupsAPI.swift:185]
- [ ] "You can't do this on this list." [ServicesGroupsAPI.swift:186]
- [ ] "The list rules don't allow this." [ServicesGroupsAPI.swift:187]
- [ ] "Admins of a list in a folder are the folder's. Change them on the folder." [ServicesGroupsAPI.swift:188]
- [ ] "That didn't go through. Try again." [ServicesGroupsAPI.swift:189]
- [ ] "A list with bills can't move in or out of a shared folder." [ServicesGroupsAPI.swift:192]
- [ ] "A folder holds up to {number} lists." [ServicesGroupsAPI.swift:193]
- [ ] "Remove the list from its folder first." [ServicesGroupsAPI.swift:194]
- [ ] "That can't go in this folder." [ServicesGroupsAPI.swift:195]
- [ ] "A folder can't go in a folder." [ServicesGroupsAPI.swift:196]
- [ ] "That list was deleted." [ServicesGroupsAPI.swift:197]
- [ ] "Only the folder's owner can add a list owned by someone else." [ServicesGroupsAPI.swift:198]
- [ ] "That folder isn't there any more." [ServicesGroupsAPI.swift:199]

## Item details

### Item page: details

- [ ] "Details from a newer version of ClearList. Update to see them." [ViewsItemDetails.swift:42]
- [ ] "Show all ({number})" / "Show less" [ViewsItemDetails.swift:58]
- [ ] "Add Detail" [ViewsItemDetails.swift:69]
- [ ] "Status" [ViewsItemDetails.swift:131]
- [ ] "Photo taken at" [ViewsItemDetails.swift:158]
- [ ] "Place" [ViewsItemDetails.swift:158]
- [ ] "Within about {number} m" [ViewsItemDetails.swift:162]
- [ ] "Where the photo was taken, not necessarily where this is" [ViewsItemDetails.swift:163]
- [ ] "Link" / "Link from a code" [ViewsItemDetails.swift:169]
- [ ] "Open {place} in Maps" / "Open {link}" — VoiceOver [ViewsItemDetails.swift:267]
- [ ] "Which date is it?" — suggestion when a date reads two ways [ViewsItemDetails.swift:190]
- [ ] "Which currency?" [ViewsItemDetails.swift:201]
- [ ] "Date chosen" — Undo message [ViewsItemDetails.swift:193]
- [ ] "Currency chosen" — Undo message [ViewsItemDetails.swift:204]
- [ ] "This Is Right" — menu on a value the app wasn't sure of [ViewsItemDetails.swift:299]
- [ ] "Marked as right" — Undo message [ViewsItemDetails.swift:298]
- [ ] "Move Up" / "Move Down" [ViewsItemDetails.swift:303]
- [ ] "Detail moved" — Undo message [ViewsItemDetails.swift:315]
- [ ] "Removed “{detail}”" — Undo message [ViewsItemDetails.swift:310]
- [ ] "Only admins can delete items others added." — where the delete button would be [ModelsItemRules.swift:207] (also [ViewsItemDetailSheet.swift:774])

### Add Detail / Edit Detail

- [ ] "Add Detail" / "Edit Detail" [ViewsItemDetails.swift:429]
- [ ] "Name, like Size or Seat" [ViewsItemDetails.swift:449]
- [ ] "Value" [ViewsItemDetails.swift:484]
- [ ] "Kind" [ViewsItemDetails.swift:476]
- [ ] "Kind of Date" [ViewsItemDetails.swift:393]
- [ ] "Name" [ViewsItemDetails.swift:399]
- [ ] "Address" [ViewsItemDetails.swift:401]
- [ ] "Link" [ViewsItemDetails.swift:402]
- [ ] "Status" [ViewsItemDetails.swift:411]
- [ ] "Yes" — switch label [ViewsItemDetails.swift:463]
- [ ] "Currency" [ViewsItemDetails.swift:473]
- [ ] "Date" [ViewsItemDetails.swift:491]
- [ ] "Time" [ViewsItemDetails.swift:493]
- [ ] "Detail added" / "Detail changed" / "Detail removed" — Undo messages [ViewsItemDetails.swift:595]

### Detail words (rows and pickers)

- [ ] "{date} or {date}" [UtilitiesItemDetailText.swift:52]
- [ ] "Check the date: its weekday doesn't match." [UtilitiesItemDetailText.swift:55]
- [ ] "Every day" / "Every week" / "Every month" / "Every year" [UtilitiesItemDetailText.swift:79]
- [ ] "Every {number} days" / "…weeks" / "…months" / "…years" [UtilitiesItemDetailText.swift:83]
- [ ] "Today" / "Tomorrow" / "Yesterday" / "Expired yesterday" [UtilitiesItemDetailText.swift:93]
- [ ] "In {number} days" / "{number} days ago" / "Expired {number} days ago" [UtilitiesItemDetailText.swift:98]
- [ ] "Starts" [UtilitiesItemDetailText.swift:105]
- [ ] "Ends" [UtilitiesItemDetailText.swift:106]
- [ ] "Book by" [UtilitiesItemDetailText.swift:107]
- [ ] "Cancel by" [UtilitiesItemDetailText.swift:108]
- [ ] "Expires" [UtilitiesItemDetailText.swift:109]
- [ ] "Delivery" [UtilitiesItemDetailText.swift:110]
- [ ] "Renews" [UtilitiesItemDetailText.swift:111]
- [ ] "Service due" [UtilitiesItemDetailText.swift:112]
- [ ] "Issued" [UtilitiesItemDetailText.swift:113]
- [ ] "Made" [UtilitiesItemDetailText.swift:114]
- [ ] "Date" [UtilitiesItemDetailText.swift:115]
- [ ] "The last chance to book" [UtilitiesItemDetailText.swift:122]
- [ ] "The last chance to cancel" [UtilitiesItemDetailText.swift:123]
- [ ] "It can't be used after this" [UtilitiesItemDetailText.swift:124]
- [ ] "When it should arrive" [UtilitiesItemDetailText.swift:125]
- [ ] "It renews on this date" [UtilitiesItemDetailText.swift:126]
- [ ] "A service is due" [UtilitiesItemDetailText.swift:127]
- [ ] "When it was issued, not a deadline" [UtilitiesItemDetailText.swift:128]
- [ ] "When it was made, not a deadline" [UtilitiesItemDetailText.swift:129]
- [ ] "Saved" / "To do" / "Confirmed" / "Done" / "Cancelled" — status choices [UtilitiesItemDetailText.swift:136]
- [ ] "Seen in the picture" [UtilitiesItemDetailText.swift:147]
- [ ] "A guess" [UtilitiesItemDetailText.swift:148]
- [ ] "Number" / "Amount" / "Yes or No" / "Date" / "Link" / "Place" / "Text" — kinds of detail [UtilitiesItemDetailText.swift:155]
- [ ] "Yes" / "No" [UtilitiesItemDetailText.swift:174]
- [ ] "Price" [UtilitiesItemDetailText.swift:272]
- [ ] "Link" [UtilitiesItemDetailText.swift:274]
- [ ] "Notes" [UtilitiesItemDetailText.swift:275]
- [ ] "Place" [UtilitiesItemDetailText.swift:278]
- [ ] "Due" [UtilitiesItemDetailText.swift:280]

### Show in Another List

- [ ] "Show in Another List" [ViewsItemPlaces.swift:47]
- [ ] "Details are kept in {list}" [ViewsItemPlaces.swift:28] (also the list row line, [ServicesItemPlaces.swift:27])
- [ ] "Also in {lists}" [ViewsItemPlaces.swift:31] (also the list row line, [ServicesItemPlaces.swift:28])
- [ ] "Removing it from one list leaves the others." [ViewsItemPlaces.swift:32]
- [ ] "Still in {lists}" — after removing it from one list [ServicesItemPlaces.swift:270]
- [ ] "{list} (shared)" [ViewsItemPlaces.swift:37]

### What a shared list will get

- [ ] "Everyone on {list} will see" [ViewsItemPlaces.swift:112]
- [ ] "Your notes, photos, price and where a photo was taken stay with you." [ViewsItemPlaces.swift:114]
- [ ] "What it is: {type}" [ViewsItemPlaces.swift:139]
- [ ] "Words for it: {words}" [ViewsItemPlaces.swift:141]
- [ ] "Its icon" [ViewsItemPlaces.swift:142]

### Reminders on an item

- [ ] "Expired. It stays on your list." [ViewsWhenWhere.swift:66]
- [ ] "Passed. It stays on your list." [ViewsWhenWhere.swift:67]
- [ ] "Next reminder: {date and time}" [ViewsWhenWhere.swift:80]
- [ ] "No reminder still to come." [ViewsWhenWhere.swift:82]
- [ ] "Change Reminder…" [ViewsWhenWhere.swift:85]
- [ ] "Remind Me Before These Dates" [ViewsWhenWhere.swift:179]
- [ ] "Remind Me on the Day" / "Remind Me 1 Day Before" / "Remind Me {number} Days Before" [ViewsWhenWhere.swift:181]
- [ ] "Choose When…" [ViewsWhenWhere.swift:98]
- [ ] "Use the List's Setting" [ViewsWhenWhere.swift:101]
- [ ] "Notifications are off for ClearList, so this won't arrive." [ViewsWhenWhere.swift:107]
- [ ] "Open Settings" [ViewsWhenWhere.swift:108]
- [ ] "Snooze…" [ViewsWhenWhere.swift:136]
- [ ] "In 1 Hour" / "This Evening" / "Tomorrow" / "In a Week" [ViewsWhenWhere.swift:162]
- [ ] "Dismiss Next Reminder" [ViewsWhenWhere.swift:143]
- [ ] "Undo Snooze and Dismiss" [ViewsWhenWhere.swift:146]

### Reminder sheet (the timing rows also appear in Date Reminders)

- [ ] "Reminder" [ViewsWhenWhere.swift:400]
- [ ] "Remind Me About This" [ViewsWhenWhere.swift:392]
- [ ] "How Long Before" [ViewsWhenWhere.swift:243]
- [ ] "On the day" / "1 day before" / "{number} days before" [ViewsWhenWhere.swift:266]
- [ ] "Another: {days before}" [ViewsWhenWhere.swift:252]
- [ ] "Add {days before}" [ViewsWhenWhere.swift:254]
- [ ] "At" — time picker [ViewsWhenWhere.swift:259]

### Find the Place

- [ ] "Find the Place…" — button on the item [ViewsWhenWhere.swift:47]
- [ ] "Find the Place" — title [ViewsWhenWhere.swift:497]
- [ ] "Near where the photo was taken: “{name}”" [ViewsWhenWhere.swift:481]
- [ ] "No places found near where the photo was taken." [ViewsWhenWhere.swift:455]
- [ ] "Its name matches the photo, close to where you took it" [ViewsWhenWhere.swift:466]
- [ ] "Everyone on this list will see the place you choose." [ViewsWhenWhere.swift:484]
- [ ] "Nothing is added until you choose." [ViewsWhenWhere.swift:485]
- [ ] "Search for Another Name" [ViewsWhenWhere.swift:488]
- [ ] "Share this place with everyone on the list?" [ViewsWhenWhere.swift:505]
- [ ] "Share Place" [ViewsWhenWhere.swift:507]
- [ ] "Place added" — Undo message [ViewsWhenWhere.swift:544]

### Smart Inbox: photo location

- [ ] "Keep where you took this photo" [ViewsWhenWhere.swift:572]
- [ ] "Within about {number} m. Not sent to ClearList or the AI service, and not shown to anyone you share with." [ViewsWhenWhere.swift:574]

### Cancel-by date

- [ ] "Add Cancel-by Date" / "Change Cancel-by Date" [ViewsCancelByRow.swift:25]
- [ ] "Cancel By" — title [ViewsCancelByRow.swift:129]
- [ ] "Has a Time" [ViewsCancelByRow.swift:95]
- [ ] "Time Zone" [ViewsCancelByRow.swift:104]
- [ ] "The message gave no time zone, so this one was assumed. Saving confirms it." [ViewsCancelByRow.swift:110]
- [ ] "ClearList reminds you the day before." [ViewsCancelByRow.swift:111]
- [ ] "Clear Date" [ViewsCancelByRow.swift:117]
- [ ] "Cancel-by date saved" / "Cancel-by date cleared" — VoiceOver [ViewsCancelByRow.swift:65]

## Inbox

### Inbox: settings (Smart Inbox)

- [ ] "Let ClearList Read What You Send?" — consent title [ViewsInboxSettingsSection.swift:29]
- [ ] "ClearList sends what you share with Smart Inbox to Anthropic, our AI provider, to read and sort it. We remove the personal details we can, but some may still be shared, including any health or other sensitive details. Nothing is filed until you confirm it, unless you turn on automatic filing. By agreeing, you consent to this. You can change this in Settings." [ViewsInboxSettingsSection.swift:30]
- [ ] "Reading" — picker label [ViewsInboxSettingsSection.swift:51]
- [ ] "Automatic" [ViewsInboxSettingsSection.swift:52]
- [ ] "Overnight" [ViewsInboxSettingsSection.swift:53]
- [ ] "Things you send to ClearList are read and proposed for you to confirm. Automatic filing only covers low-risk items, and you can undo any of it." — footer, Smart Filing on [ViewsInboxSettingsSection.swift:125]
- [ ] "Send a booking, receipt, recipe or link to ClearList and have it filed for you. Off by default." — footer, Smart Filing off [ViewsInboxSettingsSection.swift:126]
- [ ] "Forget What You've Learned" [ViewsInboxAutonomy.swift:33]
- [ ] "Forgotten" — after forgetting [ViewsInboxAutonomy.swift:33]
- [ ] "Forget What You've Learned?" — confirmation [ViewsInboxAutonomy.swift:37]
- [ ] "ClearList stops suggesting places from your earlier choices. They are kept only on this iPhone." [ViewsInboxAutonomy.swift:44]

### How Much It Does (the four levels)

- [ ] "Always ask" [UtilitiesInboxDestination.swift:299]
- [ ] "Suggest" [UtilitiesInboxDestination.swift:300]
- [ ] "File by itself" [UtilitiesInboxDestination.swift:301]
- [ ] "Not set" [UtilitiesInboxDestination.swift:302]
- [ ] "A level is a limit, not a switch. “File by itself” only happens when automatic filing is on and every check passes. Events, table bookings, shared places, changes and cancellations always ask." [UtilitiesInboxDestination.swift:304]

### Learned Rules screen: what ClearList has learned

- [ ] "Let ClearList File by Itself" — switch, where learned rules can't be stopped on their own [ViewsInboxLearned.swift:34]
- [ ] "Let Learned Rules File by Themselves" [ViewsInboxLearned.swift:34]
- [ ] "Anything a learned rule would file waits for you. ClearList may still file other bookings, receipts and recipes by itself when every check passes. Places you usually choose are still suggested." — learned filing off, other filing on [UtilitiesInboxLearned.swift:121]
- [ ] "ClearList may file a booking, receipt or recipe by itself when every check passes. These always wait for you: events, table bookings, shared places, changes, cancellations, payments, links, sensitive items and anything unclear." — filing on [UtilitiesInboxLearned.swift:124]
- [ ] "Nothing files by itself, whatever ClearList has learned. Every item waits for you to approve it. Places you usually choose are still suggested." — filing off [UtilitiesInboxLearned.swift:125]
- [ ] "Places You Usually Choose" [ViewsInboxLearned.swift:83]
- [ ] "Kept only on this iPhone. They are suggested, never filed without you." [ViewsInboxLearned.swift:85]
- [ ] "{type} from {provider}" — name of a learned rule [UtilitiesInboxLearned.swift:110]
- [ ] "Forget {rule}" — VoiceOver [ViewsInboxLearned.swift:77]
- [ ] "Forgotten" — VoiceOver announcement [ViewsInboxLearned.swift:99]

### "What I Learned" card

- [ ] "What I Learned" [ViewsInboxLearned.swift:130]
- [ ] "{rule}: {place}" [ViewsInboxLearned.swift:114]
- [ ] "And {count} more" [ViewsInboxLearned.swift:118]
- [ ] "See What I've Learned" [ViewsInboxLearned.swift:122]

### Learned Rules screen: filing rules

- [ ] "Where Things Usually Go" [ViewsFilingRules.swift:58]
- [ ] "Chosen for things like it, in a row: {count}" [ViewsFilingRules.swift:41]
- [ ] "Make It a Rule" [ViewsFilingRules.swift:47]
- [ ] "Words Your Lists Have Learned" [ViewsFilingRules.swift:84]
- [ ] "From things you saved in these lists yourself. They only put a list higher in the suggestions." [ViewsFilingRules.swift:86]
- [ ] "Forget the words for {list}" — VoiceOver [ViewsFilingRules.swift:78]
- [ ] "Your Rules" [ViewsFilingRules.swift:126]
- [ ] "Things about {words}" [ViewsFilingRules.swift:97]
- [ ] "Written by you" [ViewsFilingRules.swift:99]
- [ ] "Accepted by you" [ViewsFilingRules.swift:99]
- [ ] "Remove the rule for {words}" — VoiceOver [ViewsFilingRules.swift:109]
- [ ] "Add a Rule…" [ViewsFilingRules.swift:113]
- [ ] "Reset Rules and What Was Learned" [ViewsFilingRules.swift:117]
- [ ] "Reset your rules and what was learned?" [ViewsFilingRules.swift:120]
- [ ] "Kept only on this iPhone. A rule suggests a list first; you still save it yourself." [ViewsFilingRules.swift:128]

### Add a Rule sheet

- [ ] "Add a Rule" [ViewsFilingRules.swift:200]
- [ ] "Things About" [ViewsFilingRules.swift:184]
- [ ] "Things about" — VoiceOver for the text box [ViewsFilingRules.swift:181]
- [ ] "For example: tiles" [ViewsFilingRules.swift:179]
- [ ] "One word or a short phrase." [ViewsFilingRules.swift:186]
- [ ] "Suggest This List" [ViewsFilingRules.swift:190]
- [ ] "Choose…" [ViewsFilingRules.swift:191]

### Inbox list and rows

- [ ] "Waiting: Reading Is Paused" — reading is stopped for everyone [UtilitiesInboxSheetModel.swift:128]
- [ ] "Nothing to add was found." [UtilitiesInboxSheetModel.swift:148]
- [ ] "Dismiss {title}" — VoiceOver [UtilitiesInboxSheetModel.swift:179]
- [ ] "ClearList can't dismiss this yet. Try again later." [UtilitiesInboxSheetModel.swift:210]
- [ ] "Kept as an item" [UtilitiesInboxSheetModel.swift:279]
- [ ] "Details for an item" [UtilitiesInboxSheetModel.swift:280]

### Suggested place card (inbox review)

- [ ] "Suggested" [ViewsInboxDestination.swift:126]
- [ ] "Your choice" [ViewsInboxDestination.swift:126]
- [ ] "Based on: {words}" [UtilitiesInboxLearned.swift:70]
- [ ] "Change…" [ViewsInboxDestination.swift:166]
- [ ] "Make New Trip" [ViewsInboxDestination.swift:171]
- [ ] "Make new trip to {place}" — VoiceOver [ViewsInboxDestination.swift:178]
- [ ] "Save to {place}" — VoiceOver [ViewsInboxDestination.swift:178]
- [ ] "Choose Where to Save" [ViewsInboxDestination.swift:182]
- [ ] "That can't be saved. Check the details." [ViewsInboxDestination.swift:193]
- [ ] "Phone calendar" [UtilitiesInboxDestination.swift:233]
- [ ] "New trip “{name}”" [UtilitiesInboxDestination.swift:235]
- [ ] "New trip" [UtilitiesInboxDestination.swift:235]
- [ ] "Kept for later" [UtilitiesInboxDestination.swift:237]
- [ ] "A place not on this iPhone" [UtilitiesInboxDestination.swift:239]
- [ ] "{place} and {place}" — calendar plus a list or trip [UtilitiesInboxDestination.swift:241]

### What kind of thing it is (top of an inbox item)

- [ ] "Flight" [UtilitiesInboxDestination.swift:152]
- [ ] "Train journey" [UtilitiesInboxDestination.swift:153]
- [ ] "Coach journey" [UtilitiesInboxDestination.swift:154]
- [ ] "Ferry crossing" [UtilitiesInboxDestination.swift:155]
- [ ] "Hotel stay" [UtilitiesInboxDestination.swift:156]
- [ ] "Car hire" [UtilitiesInboxDestination.swift:157]
- [ ] "Concert" [UtilitiesInboxDestination.swift:158]
- [ ] "Theatre" [UtilitiesInboxDestination.swift:159]
- [ ] "Sport" [UtilitiesInboxDestination.swift:160]
- [ ] "Cinema" [UtilitiesInboxDestination.swift:161]
- [ ] "Restaurant booking" [UtilitiesInboxDestination.swift:162]
- [ ] "Appointment" [UtilitiesInboxDestination.swift:163]
- [ ] "Delivery" [UtilitiesInboxDestination.swift:164]
- [ ] "Invoice" [UtilitiesInboxDestination.swift:165]
- [ ] "Place" [UtilitiesInboxDestination.swift:166]
- [ ] "Travel booking" [UtilitiesInboxDestination.swift:170]
- [ ] "Event" [UtilitiesInboxDestination.swift:171]
- [ ] "Shopping" [UtilitiesInboxDestination.swift:173]
- [ ] "Receipt" [UtilitiesInboxDestination.swift:174]
- [ ] "Recipe" [UtilitiesInboxDestination.swift:175]
- [ ] "Link" [UtilitiesInboxDestination.swift:176]
- [ ] "Document" [UtilitiesInboxDestination.swift:177]
- [ ] "Not sure what this is" [UtilitiesInboxDestination.swift:178]
- [ ] "Says it is from {name}. ClearList can't check that." — only a "From:" line says who sent it [UtilitiesInboxDestination.swift:200]
- [ ] "Shared from {name}" [UtilitiesInboxDestination.swift:200]
- [ ] "Cancel by {date and time} (no time zone given, so taken as local time)" [UtilitiesInboxDestination.swift:206]
- [ ] "Cancel by {date and time} ({zone})" [UtilitiesInboxDestination.swift:207]

### Why a place is suggested

- [ ] "You saved the last {count} from this sender here." [UtilitiesInboxDestination.swift:248]
- [ ] "You saved the last {count} like this here." [UtilitiesInboxDestination.swift:249]
- [ ] "The dates and the place match this trip." [UtilitiesInboxDestination.swift:251]
- [ ] "It falls within this trip's dates." [UtilitiesInboxDestination.swift:251]
- [ ] "It lasts more than a day and no trip covers it." [UtilitiesInboxDestination.swift:253]
- [ ] "No trip covers these dates." [UtilitiesInboxDestination.swift:253]
- [ ] "It's short and has a date, so it goes in your calendar." [UtilitiesInboxDestination.swift:255]
- [ ] "It has a date." [UtilitiesInboxDestination.swift:255]
- [ ] "Its name matches who it is from." [UtilitiesInboxDestination.swift:257]
- [ ] "Its name matches the place." [UtilitiesInboxDestination.swift:258]
- [ ] "Its name matches the title." [UtilitiesInboxDestination.swift:258]
- [ ] "Its folder's name matches." [UtilitiesInboxDestination.swift:259]
- [ ] "Its name fits this kind of item." [UtilitiesInboxDestination.swift:260]
- [ ] "This trip is close to these dates." [UtilitiesInboxDestination.swift:261]
- [ ] "You used it recently." [UtilitiesInboxDestination.swift:262]
- [ ] "You started here." [UtilitiesInboxDestination.swift:264]
- [ ] "Your rule." [UtilitiesInboxDestination.swift:265]
- [ ] "It belongs with something you saved here." [UtilitiesInboxDestination.swift:266]
- [ ] "It fits what ClearList learned this list is for." [UtilitiesInboxDestination.swift:268]
- [ ] "It fits what this list is for." [UtilitiesInboxDestination.swift:268]
- [ ] "The reading says it fits this list." / "The reading says it may fit this list." [UtilitiesInboxDestination.swift:269]
- [ ] "It may fit: this list is about something like it." [UtilitiesInboxDestination.swift:270]
- [ ] "An earlier part of this booking is on this trip." [UtilitiesInboxDestination.swift:271]
- [ ] "Suggested from the item." [UtilitiesInboxDestination.swift:272]

### Save To picker

- [ ] "Save To" [ViewsInboxDestination.swift:273]
- [ ] "Make Trip" [ViewsInboxDestination.swift:283]
- [ ] "Phone Calendar" [ViewsInboxDestination.swift:307]
- [ ] "You check the entry before it's added." [ViewsInboxDestination.swift:310]
- [ ] "No list or trip" [ViewsInboxDestination.swift:316]
- [ ] "New Trip “{name}”" [ViewsInboxDestination.swift:313]
- [ ] "New Trip" [ViewsInboxDestination.swift:318]
- [ ] "Suggested" — section heading [ViewsInboxDestination.swift:324]
- [ ] "Lists" [ViewsInboxDestination.swift:325]
- [ ] "Projects" [ViewsInboxDestination.swift:327]
- [ ] "Trips" [ViewsInboxDestination.swift:328]
- [ ] "Folders" [ViewsInboxDestination.swift:356]
- [ ] "Shared: others will see it" [ViewsInboxDestination.swift:364]

### After you choose a place

- [ ] "Saved to: {place}" [ViewsInboxDestination.swift:417]
- [ ] "Saving to: {place}" [ViewsInboxDestination.swift:417]
- [ ] "Finish on This iPhone" — another device's turn has run out [ViewsInboxDestination.swift:429]
- [ ] "Being added on another device." [ViewsInboxDestination.swift:431]
- [ ] "Adding…" [ViewsInboxDestination.swift:436]
- [ ] "Add to Calendar" [ViewsInboxDestination.swift:451]
- [ ] "Not Now" — calendar only, stops waiting [ViewsInboxDestination.swift:453]
- [ ] "Undo can't remove a calendar entry. You can delete it in Calendar." [UtilitiesInboxDestination.swift:286]
- [ ] "Not in your calendar yet." [UtilitiesInboxDestination.swift:287]
- [ ] "Added to your calendar." [UtilitiesInboxDestination.swift:291]
- [ ] "Your calendar was opened." [UtilitiesInboxDestination.swift:292]
- [ ] "The place you chose isn't there any more. Choose again." [UtilitiesInboxDestination.swift:221]
- [ ] "The place you chose is archived. Choose again." [UtilitiesInboxDestination.swift:222]
- [ ] "You can only view the place you chose. Choose again." [UtilitiesInboxDestination.swift:223]
- [ ] "The place you chose has changed. Choose again." [UtilitiesInboxDestination.swift:224]
- [ ] "Nothing was added to your calendar. Choose again when you like." [UtilitiesInboxDestination.swift:225]
- [ ] "That didn't save. Try again." [UtilitiesInboxDestination.swift:226]
- [ ] "Some values had changed, so they were left as they were." — notice after adding details to an item [ServicesInboxStore.swift:655]

### Phone calendar: clashes and Undo

- [ ] "Already in your calendar" [ServicesInboxCalendar.swift]
- [ ] "At the same time: {name}, {time}" — more than one are joined with "; " [ServicesInboxCalendar.swift]
- [ ] "Untitled event" — an event with no name [ServicesInboxCalendar.swift]
- [ ] "Add to your calendar?" — the question after the tap [ServicesInboxCalendar.swift]
- [ ] "Add Anyway" [ServicesInboxCalendar.swift]
- [ ] "Don’t Add" [ServicesInboxCalendar.swift]
- [ ] "Removed from your calendar." [ServicesInboxCalendar.swift]
- [ ] "It was already gone from your calendar." [ServicesInboxCalendar.swift]
- [ ] "This entry repeats, so delete it in Calendar." [ServicesInboxCalendar.swift]
- [ ] "Other people are invited, so delete it in Calendar." [ServicesInboxCalendar.swift]
- [ ] "ClearList can’t see your calendar now. Delete the entry in Calendar." [ServicesInboxCalendar.swift]
- [ ] "ClearList couldn’t remove it. Delete it in Calendar." [ServicesInboxCalendar.swift]
- [ ] "Changed in your calendar" [ServicesInboxCalendar.swift]
- [ ] "You’ve changed “{name}” since it was added. Remove it anyway?" [ServicesInboxCalendar.swift]
- [ ] "Remove" [ServicesInboxCalendar.swift]
- [ ] "Keep" [ServicesInboxCalendar.swift]
- [ ] "Left in your calendar." [ServicesInboxCalendar.swift]
- [ ] "Undone. {what happened to the entry}" — the notice after Undo, such as "Undone. Removed from your calendar.", or "Undone. Undo can't remove a calendar entry. You can delete it in Calendar." when ClearList has no access to it [ServicesInboxStore.swift]
- [ ] "ClearList checks your calendar for clashes when you add something, removes what it added if you tap Undo and, if you turn on Calendar Scanning, looks for upcoming trips." — the system’s calendar access prompt [Info.plist]

### "Added to" notice

- [ ] "Added to {place}" [ViewsInboxFiledNotice.swift:37]
- [ ] ". Undo is available." — spoken by VoiceOver after the notice [ViewsInboxFiledNotice.swift:72]

### Places list for an item

- [ ] "Save to" [ViewsInboxItemPlaces.swift:59]
- [ ] "Give it a name first." [ViewsInboxItemPlaces.swift:62]
- [ ] "Both of these fit. Which one?" [ViewsInboxItemPlaces.swift:63]
- [ ] "Show all" [ViewsInboxItemPlaces.swift:76]
- [ ] "Keep for Later" [ViewsInboxItemPlaces.swift:82]
- [ ] "A private list for things with no other home" [ViewsInboxItemPlaces.swift:83]
- [ ] "Suggested" [ViewsInboxItemPlaces.swift:110]
- [ ] "You started here" [ViewsInboxItemPlaces.swift:136]
- [ ] "Your rule" [ViewsInboxItemPlaces.swift:137]
- [ ] "It belongs with something here" [ViewsInboxItemPlaces.swift:138]
- [ ] "Fits: {words}" [ViewsInboxItemPlaces.swift:139]
- [ ] "Chosen for things like it, in a row: {count}" [ViewsInboxItemPlaces.swift:141]
- [ ] "That can't be saved. Check the details." [ViewsInboxItemPlaces.swift:151]
- [ ] "Kept for later" — name of the private list it creates [ServicesInboxItemActions.swift:194]

### Inbox item review card (new item)

- [ ] "Not sure what this is" [ViewsInboxItemReview.swift:151]
- [ ] "Give it a name and keep it, or dismiss it." [ViewsInboxItemReview.swift:153]
- [ ] "Name" [ViewsInboxItemReview.swift:157]
- [ ] "Note" [ViewsInboxItemReview.swift:161]
- [ ] "This can't be shown by this version of ClearList." [ViewsInboxItemReview.swift:181]
- [ ] "Not shown: {things}" [ViewsInboxItemReview.swift:199]
- [ ] "That can't be saved. Check the details." [ViewsInboxItemReview.swift:227]
- [ ] "The name" / "The note" / "The details" — inserted into an error about a field that is empty or too long [ViewsInboxItemReview.swift:22, 25, 31]

### Inbox review card (details for an existing item)

- [ ] "Details for {item}" [ViewsInboxItemReview.swift:257]
- [ ] "Nothing new was found." [ViewsInboxItemReview.swift:261]
- [ ] "Add to Item" [ViewsInboxItemReview.swift:267]
- [ ] "The item this is for isn't on this iPhone." [ViewsInboxItemReview.swift:274]
- [ ] "Now: {value}" [ViewsInboxItemReview.swift:296]
- [ ] "New: {value}" [ViewsInboxItemReview.swift:297]
- [ ] "Place" [ViewsInboxItemReview.swift:116]
- [ ] "Link" [ViewsInboxItemReview.swift:117]
- [ ] "What it is" [ViewsInboxItemReview.swift:118]
- [ ] "Summary" [ViewsInboxItemReview.swift:119]
- [ ] "Words for it" [ViewsInboxItemReview.swift:120]
- [ ] "Look" [ViewsInboxItemReview.swift:121]
- [ ] "The item has changed. Check the values again." [ViewsInboxItemReview.swift:334]

### Add from Photo or File (camera button and its messages)

- [ ] "Take Photo" [ViewsSmartCapture.swift:49]
- [ ] "Note Where Photos Are Taken" [ViewsSmartCapture.swift:57]
- [ ] "Choose Photos" [ViewsSmartCapture.swift:62]
- [ ] "Choose Files" [ViewsSmartCapture.swift:63]
- [ ] "Scan Document" [ViewsSmartCapture.swift:66]
- [ ] "Paste" [ViewsSmartCapture.swift:68]
- [ ] "Add from Photo or File" — button text and VoiceOver [ViewsSmartCapture.swift:72]
- [ ] "There is nothing to paste." [ViewsSmartCapture.swift:113]
- [ ] "Camera access is off" [ViewsSmartCapture.swift:184]
- [ ] "Choose a Photo" [ViewsSmartCapture.swift:185]
- [ ] "Open Settings" [ViewsSmartCapture.swift:186]
- [ ] "You can still choose a photo or a file." [ViewsSmartCapture.swift:189]
- [ ] "Location access is off" [ViewsSmartCapture.swift:191]
- [ ] "Photos are added without a place until you allow ClearList to use your location in Settings." [ViewsSmartCapture.swift:195]
- [ ] "Turn on Smart filing to add from a photo or file" [ViewsSmartCapture.swift:197]
- [ ] "Saving on device…" [ViewsSmartCapture.swift:224]

### File by Hand sheet

- [ ] "File by Hand" [ViewsSmartCapture.swift:380]
- [ ] "Name" [ViewsSmartCapture.swift:358]
- [ ] "List" [ViewsSmartCapture.swift:360]
- [ ] "This isn't waiting on this phone any more. Check your Inbox." [ViewsSmartCapture.swift:266]
- [ ] "That photo couldn't be read, so nothing was saved." [ViewsSmartCapture.swift:267]
- [ ] "Only the name is kept. The file itself is not." — no words read from the file [ViewsSmartCapture.swift:277]
- [ ] "The words read from the file are kept. The file itself is not." [ViewsSmartCapture.swift:278]

### Downloaded data (folder name and the README inside it)

- [ ] "ClearList data export" — folder and zip name [ServicesInboxExport.swift:289]
- [ ] "ClearList data export" — README first line [ServicesInboxExport.swift:307]
- [ ] "clearlist-account-export.json is plain JSON: a copy of the data ClearList holds for your account. "account" is your profile, sign-in details, notification settings, devices (without their tokens), plans and betas. "sections" holds your lists, trips, items, activity, bills, recipes, trip planning and usage records, each as the rows stored for you. Other people appear only where you already see them on your own rows." [ServicesInboxExport.swift:312]
- [ ] "Your account data (lists, items, bills and so on) isn't included, because ClearList's server can't produce it yet. Only your Smart Inbox data is here. Download again later to get the rest." [ServicesInboxExport.swift:319]
- [ ] "Keep these files somewhere private. They can contain personal details, the full text of what you sent and your original files." — the part after "details" only when inbox files are included [ServicesInboxExport.swift:328]
- [ ] "clearlist-device-export.json is plain JSON from this device (and your iCloud): your recipes with their favourites, tags and notes, your projects with their tasks and links, planned meals, what meal plans added to shopping lists, where-to-stay drafts, what ClearList learned your lists are for, and what you noted at home." [ServicesInboxExport.swift:335]
- [ ] "clearlist-smart-inbox-export.json is plain JSON: the Smart Inbox data ClearList holds for your account, which is what you sent, what ClearList read from it, what it proposed and what you decided, your Smart Inbox settings and the rules it learned. "imports" lists everything you sent. "originals" lists the files ClearList still keeps. Each one saved here has a "file" path inside the "originals" folder next to it." [ServicesInboxExport.swift:339]
- [ ] "Records already filed into your lists and trips are not part of the Smart Inbox file; they are in the account file." [ServicesInboxExport.swift:341]
- [ ] "Originals not included ({count}). Each is marked "not_included" in the JSON. Download again later to try once more." [ServicesInboxExport.swift:346]
- [ ] "- import {id}, attachment {id}: {reason}" — one line per missing original [ServicesInboxExport.swift:348]

### Receipt, bill and booking scanning

- [ ] "Read with AI" — first-time notice title [ServicesAIScanNotice.swift:32]
- [ ] "ClearList sends this photo and its extracted text to Anthropic, our AI provider, to read it. We remove the personal details we can, but some may still be shared. By continuing, you agree to this. You can change this in Settings." [ServicesAIScanNotice.swift:33]
- [ ] "ClearList sends this booking's text, or its photo and extracted text, to Anthropic, our AI provider, to read it. We remove the personal details we can, but some may still be shared. By continuing, you agree to this. You can change this in Settings." [ServicesAIScanNotice.swift:34]
- [ ] "Use On-Device" [ServicesAIScanNotice.swift:36]
- [ ] "Read with your own Anthropic key." [ServicesAIScanNotice.swift:91]
- [ ] "Personal details couldn't be hidden on the photo, so it stayed on your phone." — shown after "The AI didn't read this receipt, so your phone did. Check the items." [ServicesPhotoRedactionLogic.swift:242]

### Widget notices (approving ticks)

- [ ] "Sign in to ClearList to approve." [AppIntentsApproveTicksIntent.swift:74]
- [ ] "Couldn't approve. Open ClearList to try again." [AppIntentsApproveTicksIntent.swift:75]
- [ ] "You can't approve ticks on {list} any more." — "this list" if the name is unknown [AppIntentsApproveTicksIntent.swift:76]

## Ask

### Ask field (dictation)

- [ ] "Stop dictating" — VoiceOver [ViewsAskEntry.swift:46]
- [ ] "Dictate" — VoiceOver [ViewsAskEntry.swift:46]
- [ ] "To dictate, allow Microphone and Speech Recognition for ClearList in Settings." [ViewsAskEntry.swift:77]
- [ ] "Dictation isn't available right now." [ViewsAskEntry.swift:79]

### Ask sheet: writing a question

- [ ] "Ask ClearList" — title [ViewsAskSheet.swift:40]
- [ ] "About {name}" [ViewsAskSheet.swift:119]
- [ ] "Not About This" [ViewsAskSheet.swift:120]
- [ ] "What would you like to ask?" [ViewsAskSheet.swift:122]
- [ ] "Nothing is sent yet. You see what would go first." [ViewsAskSheet.swift:128]
- [ ] "Try" — heading over examples [ViewsAskSheet.swift:132]
- [ ] "Make a packing list for a weekend away" [UtilitiesAskExtras.swift:23]
- [ ] "Plan a dinner party for 6 on Saturday" [UtilitiesAskExtras.swift:23]
- [ ] "Suggest a quick dinner for tonight" [UtilitiesAskExtras.swift:23]
- [ ] "What meals could I make from this list?" [UtilitiesAskExtras.swift:24]
- [ ] "What might be missing from this list?" [UtilitiesAskExtras.swift:24]
- [ ] "What is left on this list?" [UtilitiesAskExtras.swift:25]
- [ ] "What should I do first on this list?" [UtilitiesAskExtras.swift:25]
- [ ] "Plan the menu, shopping and timings for this dinner party" [UtilitiesAskExtras.swift:26]
- [ ] "What is left to do for this?" [UtilitiesAskExtras.swift:26]
- [ ] "What is planned this week?" [UtilitiesAskExtras.swift:27]
- [ ] "Suggest a dinner for a free day" [UtilitiesAskExtras.swift:27]
- [ ] "What should happen next on this project?" [UtilitiesAskExtras.swift:28]
- [ ] "Who has what on this project?" [UtilitiesAskExtras.swift:28]

### Ask sheet: agreement

- [ ] "Before you ask" [ViewsAskSheet.swift:155]
- [ ] "Your question, and what is shown to you before you send it, may be shared with Anthropic, our AI provider, to answer it. That can include names and details from your lists, and in a shared list, words other people wrote. Nothing is sent until you tap Send. By continuing, you agree to this. You can withdraw it in Settings." [UtilitiesAskCards.swift:57]
- [ ] "Update ClearList to use Ask ClearList." [ViewsAskSheet.swift:156]
- [ ] "Not Now" [ViewsAskSheet.swift:161]
- [ ] "Add as Item Instead" [ViewsAskSheet.swift:107]

### Ask sheet: which one do you mean

- [ ] "Send this shared list?" [ViewsAskSheet.swift:169]
- [ ] "Which one do you mean?" [ViewsAskSheet.swift:169]
- [ ] "Is this the one you mean?" [ViewsAskSheet.swift:170]
- [ ] "What is this about?" [ViewsAskSheet.swift:170]
- [ ] "It holds other people's words too." [ViewsAskSheet.swift:171]
- [ ] "{title}, a shared {kind}, {detail}" — choice button; "a {kind}" if not shared [ViewsAskSheet.swift:173]
- [ ] "1 item" / "{count} items" — tells apart two with one name [ServicesAskSession.swift:232]

### Ask sheet: before sending, and sending

- [ ] "This doesn't look like something ClearList can help with. It answers about your lists, plans, recipes and documents. You can still send it." [ViewsAskSheet.swift:190]
- [ ] "What will be sent" [ViewsAskSheet.swift:195]
- [ ] "Earlier I asked: “{question}” Now: {follow-up}" — text sent for a follow-up [UtilitiesAskExtras.swift:40]
- [ ] "• Your earlier question: “{question}”" [ViewsAskSheet.swift:196]
- [ ] "Nothing from your lists goes with it." [ViewsAskSheet.swift:198]
- [ ] "{count} more didn't fit and won't be sent." [ViewsAskSheet.swift:205]
- [ ] "Today's date, your time zone and your language go too." [ViewsAskSheet.swift:207]
- [ ] "This may be shared with Anthropic. Sending means you agree to that." [ViewsAskSheet.swift:208]
- [ ] "Send Anyway" [ViewsAskSheet.swift:212]
- [ ] "Asking…" [ViewsAskSheet.swift:85]

### Ask sheet: the answer

- [ ] "Answer" [ViewsAskSheet.swift:242]
- [ ] "From your data" [ViewsAskSheet.swift:246]
- [ ] "“{quote}” in {title}" [ViewsAskSheet.swift:249]
- [ ] "Sources: {names}" [ViewsAskSheet.swift:256]
- [ ] "One question" [ViewsAskSheet.swift:260]
- [ ] "Ask again with that added." [ViewsAskSheet.swift:262]
- [ ] "Not enough to go on" [ViewsAskSheet.swift:266]
- [ ] "Nothing changes until you approve it." [ViewsAskSheet.swift:273]
- [ ] "Missing: {things}" [ViewsAskSheet.swift:281]
- [ ] "Disagrees: {things}" [ViewsAskSheet.swift:282]
- [ ] "Ask a follow-up" [ViewsAskSheet.swift:143]
- [ ] "One more question" [ViewsAskSheet.swift:144]

### Ask card (a proposed change)

- [ ] "Others on this list will see the change." [UtilitiesAskCards.swift:237]
- [ ] "something that isn't here" — stands in for a missing name [UtilitiesAskCards.swift:244]
- [ ] "Now: {value}" [UtilitiesAskCards.swift:247]
- [ ] "On {list}" [UtilitiesAskCards.swift:248]
- [ ] "Look at {name}" [UtilitiesAskCards.swift:251]
- [ ] "New list “{title}”" [UtilitiesAskCards.swift:253]
- [ ] "Create List" [UtilitiesAskCards.swift:253]
- [ ] "New project “{title}”" [UtilitiesAskCards.swift:255]
- [ ] "A project has no note, so this isn't saved." [UtilitiesAskCards.swift:256]
- [ ] "Create Project" [UtilitiesAskCards.swift:257]
- [ ] "Add {count} item to {name}" — "items" when more than one [UtilitiesAskCards.swift:260]
- [ ] "Tick off “{name}”" [UtilitiesAskCards.swift:263]
- [ ] "Untick “{name}”" [UtilitiesAskCards.swift:263]
- [ ] "Tick Off" [UtilitiesAskCards.swift:263]
- [ ] "Set a reminder for “{name}”" [UtilitiesAskCards.swift:266]
- [ ] "On {day} at {time}" [UtilitiesAskCards.swift:267]
- [ ] "Set Reminder" [UtilitiesAskCards.swift:268]
- [ ] "Change the {field} of {name}" — field is "name", "place", "first day", "last day" or "note" [UtilitiesAskCards.swift:274]
- [ ] "New: {value}" [UtilitiesAskCards.swift:275]
- [ ] "Change" [UtilitiesAskCards.swift:276]
- [ ] "A trip has no note here." [UtilitiesAskCards.swift:277]
- [ ] "Recipe: {title}" [UtilitiesAskCards.swift:279]
- [ ] "Review Recipe" [UtilitiesAskCards.swift:281]
- [ ] "Meal: {title}" [UtilitiesAskCards.swift:284]
- [ ] "{meal} on {day}" [UtilitiesAskCards.swift:285]
- [ ] "Review Meal" [UtilitiesAskCards.swift:286]
- [ ] "For {guests}" [UtilitiesAskCards.swift:292]
- [ ] "Budget {amount}" [UtilitiesAskCards.swift:293]
- [ ] "Menu:" / "Shopping:" / "Preparation:" [UtilitiesAskCards.swift:294]
- [ ] "Dinner party: {title}" [UtilitiesAskCards.swift:297]
- [ ] "Review Project" [UtilitiesAskCards.swift:297]
- [ ] "Give “{name}” to {person}" — "someone" if the person is unknown [UtilitiesAskCards.swift:300]
- [ ] "Assign" [UtilitiesAskCards.swift:300]
- [ ] "File {name}" [UtilitiesAskCards.swift:302]
- [ ] "Filing is done in the Smart Inbox." [UtilitiesAskCards.swift:302]
- [ ] "A change this version doesn't know" [UtilitiesAskCards.swift:304]
- [ ] "Update ClearList to use it." [UtilitiesAskCards.swift:304]

### Ask card: status lines after you tap

- [ ] "Done." [ServicesAskSession.swift:384]
- [ ] "Sent. The tick waits for an admin." [ServicesAskSession.swift:386]
- [ ] "Already done." [ServicesAskSession.swift:408]
- [ ] ". Notifications are off for ClearList, so it won't ring." — added to a reminder message [ServicesAskSession.swift:431]
- [ ] "Edited. Check it, then approve." [ServicesAskSession.swift:355]
- [ ] "This has changed since it was shown. Check it again." [ServicesAskSession.swift:358]
- [ ] "That approval ran out. Check it, then approve again." [ServicesAskSession.swift:399]
- [ ] "Dismissed. Nothing changed." [ViewsAskSheet.swift:329]
- [ ] "It was already so." [UtilitiesAskCards.swift:133]
- [ ] "That isn't there any more, or that person isn't on the list." [UtilitiesAskCards.swift:134]
- [ ] "You can only view this. Ask its owner to make the change." [UtilitiesAskCards.swift:135]
- [ ] "The list's rules don't allow this." [UtilitiesAskCards.swift:136]
- [ ] "The trip would end before it starts, or last over a year." [UtilitiesAskCards.swift:137]
- [ ] "This trip has stops, or plans on a day being dropped. Change it in Trip Details." [UtilitiesAskCards.swift:138]
- [ ] "This couldn't be applied." [UtilitiesAskCards.swift:139]
- [ ] "Undone." [UtilitiesAskCards.swift:149]
- [ ] "Partly undone. {count} items were changed since, or the rules keep them, so they stay." — for one: "item was … keep it, so it stays" [UtilitiesAskCards.swift:150]
- [ ] "It has changed since, so it was left as it is." [UtilitiesAskCards.swift:151]
- [ ] "The list's rules don't allow undoing this." [UtilitiesAskCards.swift:152]
- [ ] "That isn't there any more." [UtilitiesAskCards.swift:153]

### Ask card: what was changed

- [ ] "It has changed since, so it was left as it is." [ServicesAskActions.swift:265]
- [ ] "You can only view this now, so it was left as it is." [ServicesAskActions.swift:266]
- [ ] "{count} items" — used inside "Added … to …" [ServicesAskActions.swift:268]
- [ ] "Added {item} to {list}" [ServicesAskActions.swift:275]
- [ ] "That list isn't there any more." [ServicesAskActions.swift:276]
- [ ] "Partly undone. {count} changed since, or the rules keep it, so it stays." [ServicesAskActions.swift:286]
- [ ] "Waiting for an admin to approve {item}." [ServicesAskActions.swift:309]
- [ ] "Ticked off {item}" / "Unticked {item}" [ServicesAskActions.swift:308]
- [ ] "That time has passed." [ServicesAskActions.swift:332]
- [ ] "Reminder set for {name}, {date}" [ServicesAskActions.swift:335]
- [ ] "Set this reminder on the list itself: it repeats, or has nothing left to tick." [ServicesAskActions.swift:360]
- [ ] "Created {list}" [ServicesAskActions.swift:393]
- [ ] "A project needs a name." [ServicesAskActions.swift:416]
- [ ] "Created the project {name}" [ServicesAskActions.swift:420]
- [ ] "Renamed to {name}" [ServicesAskActions.swift:443]
- [ ] "Changed the place of {trip}" [ServicesAskActions.swift:457]
- [ ] "Changed the dates of {trip}" [ServicesAskActions.swift:483]
- [ ] "This can't be changed here." [ServicesAskActions.swift:492]
- [ ] "Gave {item} to {person}" [ServicesAskActions.swift:511]
- [ ] "This can't be done here." [ServicesAskActions.swift:554]

### Edit a proposed change

- [ ] "Name" [UtilitiesAskCards.swift:315]
- [ ] "Items, one a line" [UtilitiesAskCards.swift:315]
- [ ] "Set it to" [UtilitiesAskCards.swift:318]
- [ ] "Title" [UtilitiesAskCards.swift:319]
- [ ] "Day" [UtilitiesAskCards.swift:319]
- [ ] "Time" [UtilitiesAskCards.swift:319]
- [ ] "New value" [UtilitiesAskCards.swift:322]
- [ ] "Not done" [ViewsAskSheet.swift:380]
- [ ] "At a set time" [ViewsAskSheet.swift:393]

### When a question fails

- [ ] "Ask Again" / "Try Again" [ViewsAskSheet.swift:96]
- [ ] "Ask ClearList couldn't be reached. Check your connection." [ServicesAskClient.swift:186]
- [ ] "Sign in again to use Ask ClearList." [ServicesAskClient.swift:187]
- [ ] "Ask ClearList isn't available." [ServicesAskClient.swift:188]
- [ ] "Your agreement is needed before a question can be sent." [ServicesAskClient.swift:189]
- [ ] "This account is being deleted." [ServicesAskClient.swift:190]
- [ ] "Something in this question isn't yours any more. Nothing was sent." [ServicesAskClient.swift:191]
- [ ] "Look at it again and approve it again." [ServicesAskClient.swift:192]
- [ ] "This can't be undone from here any more." [ServicesAskClient.swift:193]
- [ ] "Still working on it. Try again in a moment." [ServicesAskClient.swift:194]
- [ ] "This was already answered, but the reply didn't arrive. Asking again counts as a new question." [ServicesAskClient.swift:195]
- [ ] "That is too much to ask about at once. Ask about less." [ServicesAskClient.swift:196]
- [ ] "A shared list here needs choosing before it can be sent." [ServicesAskClient.swift:197]
- [ ] "This holds something that can't be sent, such as a card number." [ServicesAskClient.swift:198]
- [ ] "There is no answer to that." [ServicesAskClient.swift:199]
- [ ] "You've used all your questions for this month." [ServicesAskClient.swift:200]
- [ ] "Too many questions at once. Wait {seconds} seconds." / "Too many questions at once. Wait a moment." [ServicesAskClient.swift:202]
- [ ] "Ask ClearList is resting. Try again later." [ServicesAskClient.swift:203]
- [ ] "Couldn't answer. Try again." [ServicesAskClient.swift:204]
- [ ] "ClearList couldn't send that." [ServicesAskClient.swift:205]

### Review screens opened from an Ask card

- [ ] "Suggested by Ask ClearList. Check it before cooking." — recipe note [ViewsAskReview.swift:24]
- [ ] "Saved {recipe} to your recipes" [ViewsAskReview.swift:25]
- [ ] "Added to {plan}" [ViewsAskReview.swift:29]
- [ ] "Saved {project}" [ViewsAskReview.swift:33]
- [ ] "Meal plan" — picker label [ViewsAskReview.swift:73]
- [ ] "A new meal plan" [ViewsAskReview.swift:75]
- [ ] "Recipe" [ViewsAskReview.swift:80]
- [ ] "Not This Recipe" [ViewsAskReview.swift:81]
- [ ] "Meal" [ViewsAskReview.swift:83]
- [ ] "Day" [ViewsAskReview.swift:86]
- [ ] "Meal of the day" [ViewsAskReview.swift:89]
- [ ] "Review Meal" [ViewsAskReview.swift:97]
- [ ] "Meal plan" — name given to a new plan [ViewsAskReview.swift:127]
- [ ] "That couldn't be added to this plan." [ViewsAskReview.swift:142]

### Moving a booking into a trip

- [ ] "Move it into {trip}?" — "the trip" if unnamed [ServicesAskBooking.swift:47]
- [ ] "Which one should move?" [ServicesAskBooking.swift:47]
- [ ] "{item}, now on {list}" [ServicesAskBooking.swift:35]
- [ ] "{item}, from {list}" [ServicesAskBooking.swift:39]
- [ ] ", to {trip}" — added when several trips match [ServicesAskBooking.swift:40]
- [ ] " (shared)" [ServicesAskBooking.swift:41]
- [ ] "Others on {trip} will see it." [ServicesAskBooking.swift:57]
- [ ] "Others on {trip} will see it, with its {details}." [ServicesAskBooking.swift:57]
- [ ] "Others on {list} will no longer see it." [ServicesAskBooking.swift:59]
- [ ] "booking reference", "note", "price", "link", "details", "date and time", "place", "cancel-by date", "reminder date", "recipe name", "name of who has it" — the {details} list [ServicesAskBooking.swift:80–90]
- [ ] "Moved {item} into {trip}" [ServicesAskBooking.swift:126]
- [ ] ". Its date isn't one of the trip's days, so it has no day there" — added to the line above [ServicesAskBooking.swift:127]
- [ ] "It has changed since, so it was left as it is." [ServicesAskBooking.swift:130]

### Home answer card (worked out on the phone)

- [ ] "That isn't there any more." [ServicesAskCommands.swift:90]
- [ ] "Add {items} to {list}?" [ServicesAskCommands.swift:96]
- [ ] "Add as {names} Instead" [ServicesAskCommands.swift:100]
- [ ] "and {count} more" [ServicesAskCommands.swift:114]
- [ ] "Nothing left on {list}" / "Left on {list}" [ServicesAskCommands.swift:115]
- [ ] "{day} at {time}" [ServicesAskCommands.swift:124]
- [ ] "Now due {date}" [ServicesAskCommands.swift:125]
- [ ] "Make {item} due {when}?" [ServicesAskCommands.swift:126]
- [ ] "Remind you about {item} on {when}?" [ServicesAskCommands.swift:126]
- [ ] "On {list}" [ServicesAskCommands.swift:127]
- [ ] "Set Due Date" / "Set Reminder" [ServicesAskCommands.swift:128]
- [ ] "Tick off {item} on {list}?" / "Untick {item} on {list}?" [ServicesAskCommands.swift:133]
- [ ] "Tick Off" [ServicesAskCommands.swift:134]
- [ ] "{recipe} for {servings} (from {servings})" [ServicesAskCommands.swift:145]
- [ ] "Rounded for the kitchen." [ServicesAskCommands.swift:149]
- [ ] "Rounded. Exactly {amount} {unit}." [ServicesAskCommands.swift:153]
- [ ] "UK and US measures differ, so this is approximate." [ServicesAskCommands.swift:154]
- [ ] "{amount} is {amount} {unit}" [ServicesAskCommands.swift:155]
- [ ] "{n} week(s) and {n} day(s)" — the code writes "week"/"weeks" and "day"/"days" [ServicesAskCommands.swift:161]
- [ ] "{name} is today" / "{time span} until {name}" / "{name} was {time span} ago" [ServicesAskCommands.swift:162]
- [ ] "{name} starts on {day}" [ServicesAskCommands.swift:167]
- [ ] "{plan} and {plan}, {day} ({trip})" [ServicesAskCommands.swift:174]
- [ ] "No clashes in your trip plans" / "Plans that clash" [ServicesAskCommands.swift:178]
- [ ] "Which list?" / "Which day?" / "One item, or more?" / "Which item?" / "Which one?" [ServicesAskCommands.swift:182–186]
- [ ] "Open {list}" / "Go to Lists" [ServicesAskCommands.swift:197]
- [ ] "Share {list}" [ServicesAskCommands.swift:200]
- [ ] "Go to Folders" [ServicesAskCommands.swift:202]
- [ ] "Balances for {list}" [ServicesAskCommands.swift:205]
- [ ] "It's already so." / "ClearList didn't understand that." [ServicesAskCommands.swift:212]
- [ ] "{item}, on {list}" [ServicesAskCommands.swift:219]
- [ ] "This recipe isn't on a list." [ServicesAskCommands.swift:233]
- [ ] "{item} on {list}, due {date}" [ServicesAskCommands.swift:249]
- [ ] "and {count} more" [ServicesAskCommands.swift:257]
- [ ] "Nothing is assigned to you" / "Assigned to you" [ServicesAskCommands.swift:259]
- [ ] "Nothing is overdue" / "Overdue" [ServicesAskCommands.swift:260]
- [ ] "Nothing due {day}" / "Due {day}" — or "{day} to {day}" [ServicesAskCommands.swift:262]

### Things Ask won't do

- [ ] "ClearList doesn't delete from here. You can do it yourself on the list." [UtilitiesAskCards.swift:384]
- [ ] "Sharing is yours to do, from the list's Share screen." [UtilitiesAskCards.swift:385]
- [ ] "Inviting is yours to do, from the list's Share screen." [UtilitiesAskCards.swift:386]
- [ ] "ClearList never pays anyone. You can see who owes what and record a payment in Balances." [UtilitiesAskCards.swift:387]
- [ ] "ClearList doesn't send messages. Use your messaging app." [UtilitiesAskCards.swift:388]
- [ ] "You can only view this list. Ask its owner to make the change." [UtilitiesAskCards.swift:389]

## Trips and stays

### Trip page: Next step card

- [ ] "Next step" [ViewsTripHubSection.swift:134]
- [ ] "Copy this trip for next time" [UtilitiesTripHubText.swift:67]
- [ ] "The trip is over." [UtilitiesTripHubText.swift:67]
- [ ] "Decide about {plan name}" [UtilitiesTripHubText.swift:69]
- [ ] "this booking" — used in place of a missing plan name [UtilitiesTripHubText.swift:65]
- [ ] "Its cancel-by date is close." [UtilitiesTripHubText.swift:69]
- [ ] "Its cancel-by date is coming up." [UtilitiesTripHubText.swift:70]
- [ ] "Check overlapping plans" [UtilitiesTripHubText.swift:72]
- [ ] "{plan} and {other plan} overlap." [UtilitiesTripHubText.swift:73]
- [ ] "Two plans overlap." [UtilitiesTripHubText.swift:73]
- [ ] "Next: {plan name}" [UtilitiesTripHubText.swift:75]
- [ ] "your plan" — used in place of a missing plan name [UtilitiesTripHubText.swift:75]
- [ ] "Happening next." [UtilitiesTripHubText.swift:75]
- [ ] "Coming up." [UtilitiesTripHubText.swift:75]
- [ ] "Finish {plan name}" [UtilitiesTripHubText.swift:77]
- [ ] "Some details are missing." [UtilitiesTripHubText.swift:77]
- [ ] "Add the trip's dates" [UtilitiesTripHubText.swift:78]
- [ ] "No dates yet." [UtilitiesTripHubText.swift:78]
- [ ] "Add a first plan" [UtilitiesTripHubText.swift:79]
- [ ] "Nothing is planned yet." [UtilitiesTripHubText.swift:79]
- [ ] "Finish packing" [UtilitiesTripHubText.swift:80]
- [ ] "You leave soon." [UtilitiesTripHubText.swift:80]

### Trip page: Travellers and budget card

- [ ] "Travellers and budget" [ViewsTripHubSection.swift:175]
- [ ] "1 traveller" / "{count} travellers" [UtilitiesTripHubText.swift:24]
- [ ] "Budget {amount}" [UtilitiesTripHubText.swift:108]
- [ ] "Costs on plans {amount}" [UtilitiesTripHubText.swift:109]
- [ ] "Bills {amount}" [UtilitiesTripHubText.swift:110]
- [ ] "Over budget by at least {amount}" [UtilitiesTripHubText.swift:112]
- [ ] "At most {amount} left" [UtilitiesTripHubText.swift:112]
- [ ] "1 amount isn't known, so it isn't counted." [UtilitiesTripHubText.swift:118]
- [ ] "{count} amounts aren't known, so they aren't counted." [UtilitiesTripHubText.swift:118]
- [ ] "Add Travellers and Budget" / "Edit Travellers and Budget" [ViewsTripHubSection.swift:193]

### Trip page: overlapping plans and getting there

- [ ] "Overlapping plans" [ViewsTripHubSection.swift:208]
- [ ] "{plan} and {other plan}" [ViewsTripHubSection.swift:213]
- [ ] "Overlap on {day}: {plan} and {other plan}" — VoiceOver [ViewsTripHubSection.swift:224]
- [ ] "And {count} more" [ViewsTripHubSection.swift:228]
- [ ] "Getting there" [ViewsTripHubSection.swift:238]
- [ ] "No travel planned from {place} to {place} on {day}." [ViewsTripHubSection.swift:240]
- [ ] "{arrival name} arrives at {time}, before check-in at {time} ({stay name})." [ViewsTripHubSection.swift:245]

### Trip page: bookings card

- [ ] "Bookings" [ViewsTripHubSection.swift:268]
- [ ] "Cancelled" [ViewsTripHubSection.swift:272]
- [ ] "Cancel-by date passed: {date and time zone}" [UtilitiesTripHubText.swift:44]
- [ ] "Cancel by today: {date and time zone}" [UtilitiesTripHubText.swift:45]
- [ ] "Cancel by {date and time zone}: 1 day left" / "…: {count} days left" [UtilitiesTripHubText.swift:46]
- [ ] "Cancel by {date and time zone}" [UtilitiesTripHubText.swift:47]
- [ ] "{city} time" — the time zone shown in brackets after a date [UtilitiesTripHubText.swift:29]
- [ ] ", assumed" — added inside those brackets when the zone was guessed [UtilitiesTripHubText.swift:40]
- [ ] "Missing: {details}" [UtilitiesTripHubText.swift:56]
- [ ] "booking reference" / "confirming" — the missing details [UtilitiesTripHubText.swift:55]

### Trip page: packing, saved places and planning

- [ ] "Packing and lists" [ViewsTripHubSection.swift:299]
- [ ] "Nothing on the packing list yet" [UtilitiesTripHubText.swift:122]
- [ ] "{packed} of {total} packed" [UtilitiesTripHubText.swift:122]
- [ ] "Add Packing List" [ViewsTripHubSection.swift:319]
- [ ] "Couldn't add a packing list to this trip." [ViewsTripHubSection.swift:332]
- [ ] "Couldn't save the packing list." [ViewsTripHubSection.swift:335]
- [ ] "Saved places" [ViewsTripHubSection.swift:344]
- [ ] "In {list name}" [UtilitiesTripHubText.swift:14]
- [ ] "Idea, not on a day yet" [UtilitiesTripHubText.swift:15]
- [ ] "Show All {count} Places" [ViewsTripHubSection.swift:362]
- [ ] "Add an Idea" [ViewsTripHubSection.swift:368]
- [ ] "Planning" [ViewsTripHubSection.swift:382]
- [ ] "Where to Stay" [ViewsTripHubSection.swift:384]
- [ ] "Copy This Trip" [ViewsTripHubSection.swift:389]

### Travellers and Budget sheet

- [ ] "Travellers and Budget" [ViewsTripHubSection.swift:454]
- [ ] "Travellers" [ViewsTripHubSection.swift:427]
- [ ] "Number of people" [ViewsTripHubSection.swift:420]
- [ ] "Number of people travelling" — VoiceOver [ViewsTripHubSection.swift:424]
- [ ] "Count everyone going, whether or not they use ClearList." [ViewsTripHubSection.swift:429]
- [ ] "Budget" [ViewsTripHubSection.swift:445]
- [ ] "No budget" — empty budget box [ViewsTripHubSection.swift:432]
- [ ] "Budget amount" — VoiceOver [ViewsTripHubSection.swift:436]
- [ ] "Currency" [ViewsTripHubSection.swift:441]
- [ ] "Enter a number from 1 to 99." [ViewsTripHubSection.swift:478]
- [ ] "Enter an amount above zero." [ViewsTripHubSection.swift:479]
- [ ] "That amount is too large." [ViewsTripHubSection.swift:484]
- [ ] "Couldn't save." [ViewsTripHubSection.swift:493]

### Copy Trip sheet

- [ ] "Copy Trip" [ViewsTripCopySheet.swift:79]
- [ ] "New first day" [ViewsTripCopySheet.swift:110]
- [ ] "What to copy" [ViewsTripCopySheet.swift:120]
- [ ] "Plans" / "Ideas" / "Packing and other lists" [ViewsTripCopySheet.swift:40]
- [ ] "Notes on plans" / "Budget" [ViewsTripCopySheet.swift:41]
- [ ] "This trip can't be copied from that day." [ViewsTripCopySheet.swift:123]
- [ ] "The copy" [ViewsTripCopySheet.swift:135]
- [ ] "The trip and its stops only." [ViewsTripCopySheet.swift:129]
- [ ] "{count} plan" / "plans", "idea" / "ideas", "list item" / "list items", "note" / "notes", "budget" / "budgets", "reminder" / "reminders" — summary of what will be copied [UtilitiesTripHubText.swift:239]
- [ ] "It's yours alone, even if this trip is shared." [ViewsTripCopySheet.swift:130]
- [ ] "Booking references in names" [ViewsTripCopySheet.swift:143]
- [ ] "These names still hold a booking reference. Rename them in the copy." [ViewsTripCopySheet.swift:145]
- [ ] "Left behind" [ViewsTripCopySheet.swift:160]
- [ ] "{count} {thing} ({reason})" — each left-behind line [UtilitiesTripHubText.swift:278]
- [ ] "list" / "lists", "list item" / "list items", "budget" / "budgets", "idea" / "ideas", "plan" / "plans", "booking reference" / "booking references", "price" / "prices", "photo" / "photos", "vote" / "votes", "assignment" / "assignments", "tick" / "ticks", "note" / "notes", "link" / "links", "reminder" / "reminders", "person" / "people", "bill" / "bills" — the {thing} [UtilitiesTripHubText.swift:248]
- [ ] "from the old booking" / "from the old trip" / "other people aren't copied" / "private to the old trip" / "the copy starts unticked" / "the date would be past" / "crossed out" / "not chosen" / "nested too deeply" / "too many to copy" — the {reason} [UtilitiesTripHubText.swift:267–276]
- [ ] "Travellers, cancel-by dates and where-to-stay choices aren't copied." [ViewsTripCopySheet.swift:152]
- [ ] "The older budget figure on this trip isn't copied." [ViewsTripCopySheet.swift:154]
- [ ] "Copied. “{trip name}” is on your Lists, just for you." [ViewsTripCopySheet.swift:94]
- [ ] "Open the Copy" [ViewsTripCopySheet.swift:99]
- [ ] "Trip copied" — VoiceOver announcement [ViewsTripCopySheet.swift:179]
- [ ] "This trip can't be copied." [ViewsTripCopySheet.swift:175]
- [ ] "Couldn't save the copy." [ViewsTripCopySheet.swift:181]

### Where to Stay sheet

- [ ] "Where to Stay" [ViewsStaySheet.swift:88]
- [ ] "A newer version of ClearList saved this choice. Update ClearList to see or change it." [ViewsStaySheet.swift:72]
- [ ] "Added to the trip. Nothing has been booked." [ViewsStaySheet.swift:76]
- [ ] "A place" — stands in for an unknown name [ViewsStaySheet.swift:143]
- [ ] "Places you're considering" [ViewsStaySheet.swift:228]
- [ ] "Add the hotels or areas you have in mind." [ViewsStaySheet.swift:230]
- [ ] "Price a night in {currency}, if you know it" [ViewsStaySheet.swift:183]
- [ ] "Price a night at {place}" — VoiceOver [ViewsStaySheet.swift:189]
- [ ] "Check-in from, like 15:00" [ViewsStaySheet.swift:191]
- [ ] "Check-in from, at {place}" — VoiceOver [ViewsStaySheet.swift:191]
- [ ] "Check out by, like 11:00" [ViewsStaySheet.swift:195]
- [ ] "Check out by, at {place}" — VoiceOver [ViewsStaySheet.swift:195]
- [ ] "Write it as a 24-hour time, like 15:00." — a badly typed time [ViewsStayParts.swift:31]
- [ ] "Minimum nights" [ViewsStaySheet.swift:199]
- [ ] "Not given" [ViewsStaySheet.swift:202]
- [ ] "Remove {place}" — VoiceOver [ViewsStaySheet.swift:211]
- [ ] "{price} a night" [ViewsStaySheet.swift:214]
- [ ] "Check-in from {time}" [ViewsStaySheet.swift:215]
- [ ] "Check out by {time}" [ViewsStaySheet.swift:216]
- [ ] "At least {nights}" [ViewsStaySheet.swift:217]
- [ ] "Add a Place to Stay" [ViewsStaySheet.swift:223]
- [ ] "Plan around" [ViewsStaySheet.swift:254]
- [ ] "No day yet" [ViewsStaySheet.swift:244]
- [ ] "Only plans with a place are listed. A visit with no length counts as {minutes} minutes. Opening hours count as the same every day, and only whether the visit fits inside them is checked." [ViewsStaySheet.swift:256]
- [ ] "Opens, like 09:00" [ViewsStaySheet.swift:264]
- [ ] "{plan} opens" — VoiceOver [ViewsStaySheet.swift:264]
- [ ] "Closes, like 17:00" [ViewsStaySheet.swift:268]
- [ ] "{plan} closes" — VoiceOver [ViewsStaySheet.swift:268]
- [ ] "Open {time} to {time}" [ViewsStaySheet.swift:273]
- [ ] "Map" [ViewsStaySheet.swift:291]
- [ ] "Beds are places to stay; numbers are your plans. No routes are drawn." [ViewsStaySheet.swift:293]
- [ ] "Place to stay: {name}" — VoiceOver on a map pin [ViewsStayParts.swift:113]
- [ ] "Plan {number}: {name}" — VoiceOver on a map pin [ViewsStayParts.swift:113]
- [ ] "Getting around" [ViewsStaySheet.swift:316]
- [ ] "How you'll travel" [ViewsStaySheet.swift:300]
- [ ] "Walking" / "Car" / "Public transport" [UtilitiesTripHubText.swift:393]
- [ ] "Longest comfortable walk" / "Longest comfortable journey" [ViewsStaySheet.swift:307]
- [ ] "{minutes} min" / "{hours} h" / "{hours} h {minutes} min" — durations [UtilitiesTripHubText.swift:289]
- [ ] "Journey times you know" [ViewsStaySheet.swift:360]
- [ ] "A time you type is used both ways, instead of an estimate." [ViewsStaySheet.swift:362]
- [ ] "{from} and {to}: {duration}, typed" [ViewsStaySheet.swift:330]
- [ ] "Remove the journey time between {from} and {to}" — VoiceOver [ViewsStaySheet.swift:338]
- [ ] "From" / "To" [ViewsStaySheet.swift:344–345]
- [ ] "Choose" — nothing picked yet [ViewsStaySheet.swift:370]
- [ ] "Minutes" [ViewsStaySheet.swift:346]
- [ ] "Journey minutes" — VoiceOver [ViewsStaySheet.swift:351]
- [ ] "Add Journey Time" [ViewsStaySheet.swift:354]
- [ ] "Compare Options" / "Comparing…" [ViewsStaySheet.swift:161]
- [ ] "Add a place to stay first." [ViewsStaySheet.swift:167]
- [ ] "Options compared" — VoiceOver announcement [ViewsStaySheet.swift:600]

### Where to Stay: the compared options

- [ ] "One base" / "Two bases" / "Three bases" [UtilitiesTripHubText.swift:294]
- [ ] "1 night" / "{count} nights" [UtilitiesTripHubText.swift:292]
- [ ] "{place}: {nights} from {day}" [ViewsStaySheet.swift:446]
- [ ] "1 change of place" / "{count} changes of place" [ViewsStaySheet.swift:449]
- [ ] "{duration} of travel you typed" [UtilitiesTripHubText.swift:298]
- [ ] "About {duration} of travel, estimated from straight-line distances" [UtilitiesTripHubText.swift:300]
- [ ] "1 journey's time is unknown" / "{count} journeys' times are unknown" [UtilitiesTripHubText.swift:303]
- [ ] "{price} for {nights}, from your prices" [UtilitiesTripHubText.swift:309]
- [ ] "{nights} without a price" [UtilitiesTripHubText.swift:310]
- [ ] "The trip has too few nights." [UtilitiesTripHubText.swift:316]
- [ ] "Add more places to stay to compare this." [UtilitiesTripHubText.swift:317]
- [ ] "The minimum nights you typed don't fit this." [UtilitiesTripHubText.swift:318]
- [ ] "The stays already booked don't allow this." [UtilitiesTripHubText.swift:319]
- [ ] "Suggested: {reasons}" [UtilitiesTripHubText.swift:339]
- [ ] "the only one that works" / "best balance overall" / "as good with fewer moves" / "less travel" / "fewer changes of place" / "fewer unknown journeys" / "fits more of your activities" / "cheaper at your prices" / "fewer journeys over your limit" / "less waiting to check in" — the {reasons} for "Suggested" [UtilitiesTripHubText.swift:326–335]
- [ ] "Ranked lower: {reasons}" [UtilitiesTripHubText.swift:356]
- [ ] "more travel" / "more changes of place" / "more unknown journeys" / "fits fewer of your activities" / "more journeys over your limit" / "more waiting to check in" / "dearer at your prices" / "no better, with more moves" — the {reasons} for "Ranked lower" [UtilitiesTripHubText.swift:345–352]
- [ ] "Doesn't fit: {name} ({reason})" [UtilitiesTripHubText.swift:366]
- [ ] "open for less time than the visit" / "longer than a day of visits" / "its day isn't in the trip" / "no room on the days" — the {reason} [UtilitiesTripHubText.swift:361–364]
- [ ] "{name} isn't used: it needs at least {nights}, more than the trip has." [UtilitiesTripHubText.swift:370]
- [ ] "1 journey is over your limit" / "{count} journeys are over your limit" [UtilitiesTripHubText.swift:377]
- [ ] "{duration} between checking out and checking in" [UtilitiesTripHubText.swift:379]
- [ ] "Not checked: {items}" [UtilitiesTripHubText.swift:389]
- [ ] "opening hours" / "minimum stays" / "check-in and check-out times" / "journey length" — the {items} [UtilitiesTripHubText.swift:382–385]
- [ ] "Prices and availability aren't checked. Nothing is booked." [UtilitiesTripHubText.swift:285]
- [ ] "Choose This" [ViewsStaySheet.swift:457]
- [ ] "Choose {One/Two/Three bases}" — VoiceOver [ViewsStaySheet.swift:459]
- [ ] "The trip needs at least two days, so there is a night to stay." [UtilitiesTripHubText.swift:404]
- [ ] "The trip's days have a gap. Give its stops dates that follow on." [UtilitiesTripHubText.swift:405]
- [ ] "Tick at least one activity that has a place." [UtilitiesTripHubText.swift:406]
- [ ] "This trip is too long to compare here: 30 nights at most." [UtilitiesTripHubText.swift:407]
- [ ] "Two stays already on the trip overlap." [UtilitiesTripHubText.swift:408]
- [ ] "There are no travel times between these places." [UtilitiesTripHubText.swift:409]
- [ ] "Choose an option first." [UtilitiesTripHubText.swift:410]
- [ ] "A chosen place to stay was removed. Compare again." [UtilitiesTripHubText.swift:411]
- [ ] "The chosen nights are outside the trip's dates. Compare again." [UtilitiesTripHubText.swift:412]
- [ ] "The chosen nights overlap a stay already on the trip." [UtilitiesTripHubText.swift:413]
- [ ] "These places couldn't be compared." [UtilitiesTripHubText.swift:414]

### Where to Stay: your choice and adding to the trip

- [ ] "Your choice" [ViewsStaySheet.swift:491]
- [ ] "Nothing chosen yet." [ViewsStaySheet.swift:468]
- [ ] "{place}: {nights} from {day}" [ViewsStaySheet.swift:472]
- [ ] "Save Draft" [ViewsStaySheet.swift:479]
- [ ] "Draft saved on the trip." [ViewsStaySheet.swift:611]
- [ ] "Draft saved" — VoiceOver announcement [ViewsStaySheet.swift:612]
- [ ] "Couldn't save this draft." [ViewsStaySheet.swift:607]
- [ ] "Review and Add to Trip" [ViewsStaySheet.swift:484]
- [ ] "What will be added" [ViewsStaySheet.swift:523]
- [ ] "These stays are already on the trip." [ViewsStaySheet.swift:502]
- [ ] "Check in: {place}, {day}" [ViewsStaySheet.swift:504]
- [ ] "Check out: {place}, {day}" [ViewsStaySheet.swift:505]
- [ ] "{plan} goes on {day}" [ViewsStaySheet.swift:508]
- [ ] "Left where they are: {names}" [ViewsStaySheet.swift:511]
- [ ] "Nothing is booked. No price or reference is added." [ViewsStaySheet.swift:513]
- [ ] "Add to Trip" [ViewsStaySheet.swift:518]
- [ ] "Couldn't add these to the trip." [ViewsStaySheet.swift:639]

### Booking Changes sheet (and the plan's page)

- [ ] "Compare with Its Confirmation" — button on the plan's page [ViewsBookingChangeSheet.swift:315]
- [ ] "Booking Changes" [ViewsBookingChangeSheet.swift:111]
- [ ] "This booking is no longer on the trip." [ViewsBookingChangeSheet.swift:101]
- [ ] "Others on this trip will see your changes." [UtilitiesTripHubText.swift:18]
- [ ] "The message says this booking is cancelled." [ViewsBookingChangeSheet.swift:190]
- [ ] "Nothing new: the plan already says this." [ViewsBookingChangeSheet.swift:191]
- [ ] "This message doesn't look like it's about this booking." [ViewsBookingChangeSheet.swift:192]
- [ ] "Accept only what you want. Nothing changes until you do." [ViewsBookingChangeSheet.swift:193]
- [ ] "Cross Out the Booking" [ViewsBookingChangeSheet.swift:158]
- [ ] "Keep the Booking" [ViewsBookingChangeSheet.swift:167]
- [ ] "Crossed out. Nothing was deleted." [ViewsBookingChangeSheet.swift:152]
- [ ] "It stays on the trip, crossed out. A plan you've ticked is left as it is." [ViewsBookingChangeSheet.swift:173]
- [ ] "Number" / "Start" / "End" / "Place" / "Cost" / "Cancel by" — names of the changed details [UtilitiesTripHubText.swift:147]
- [ ] "Not set" [UtilitiesTripHubText.swift:158]
- [ ] "Plan: {current value}" [ViewsBookingChangeSheet.swift:205]
- [ ] "Message: {new value}" [ViewsBookingChangeSheet.swift:206]
- [ ] "Use {new value}" [ViewsBookingChangeSheet.swift:220]
- [ ] "Accept the new {detail}: {new value}" — VoiceOver [ViewsBookingChangeSheet.swift:222]
- [ ] "Keep as It Is" [ViewsBookingChangeSheet.swift:231]
- [ ] "Keep the {detail} as it is" — VoiceOver [ViewsBookingChangeSheet.swift:233]
- [ ] "You changed this yourself." [UtilitiesTripHubText.swift:181]
- [ ] "You may have changed this yourself." [UtilitiesTripHubText.swift:182]
- [ ] "Updated" / "Already matches" / "Kept as it is: the plan was edited since, or can't hold this" / "Kept as it was" — the result of each change [UtilitiesTripHubText.swift:224–227]
- [ ] "The end time was cleared, because the new start has no time." [ViewsBookingChangeSheet.swift:180]
- [ ] "The message gives the number {number}. The plan has nowhere to put it." [ViewsBookingChangeSheet.swift:183]
- [ ] "Couldn't save the change." [ViewsBookingChangeSheet.swift:262]

## Recipes, meals and cooking

### Recipes (the library)

- [ ] "Recipes" — screen title and section header [ViewsRecipeLibrary.swift:62]
- [ ] "Title, ingredient or tag" — search box [ViewsRecipeLibrary.swift:66]
- [ ] "Add Recipe" — VoiceOver on + [ViewsRecipeLibrary.swift:116]
- [ ] "By Hand" [ViewsRecipeLibrary.swift:101]
- [ ] "Send to Smart Inbox" [ViewsRecipeLibrary.swift:110]
- [ ] "Meal plans" [ViewsRecipeLibrary.swift:141]
- [ ] "Meal plan" — name given to a new plan [ViewsRecipeLibrary.swift:130]
- [ ] "Plan This Week's Meals" [ViewsRecipeLibrary.swift:134]
- [ ] "What’s at Home" [ViewsRecipeLibrary.swift:149]
- [ ] "Favourites only" [ViewsRecipeLibrary.swift:158]
- [ ] "No Recipes Yet" [ViewsRecipeLibrary.swift:163]
- [ ] "Add one by hand, from a link, from text or from a photo." [ViewsRecipeLibrary.swift:165]
- [ ] "No favourites yet." / "Nothing matches." [ViewsRecipeLibrary.swift:171]
- [ ] "Favourite" — VoiceOver on the heart [ViewsRecipeLibrary.swift:184]
- [ ] "Recipe Not Available" [ViewsRecipeLibrary.swift:79]
- [ ] "It was deleted." [ViewsRecipeLibrary.swift:79]
- [ ] "Plan Not Available" [ViewsRecipeLibrary.swift:87]
- [ ] "It was deleted or is no longer shared with you." [ViewsRecipeLibrary.swift:88]

### Importing a recipe

- [ ] "From a Link" [ViewsRecipeImport.swift:23]
- [ ] "From Pasted Text" [ViewsRecipeImport.swift:24]
- [ ] "From a Photo or File" [ViewsRecipeImport.swift:25]
- [ ] "Recipe link" [ViewsRecipeImport.swift:93]
- [ ] "https://example.com/recipe" — example in the link box [ViewsRecipeImport.swift:93]
- [ ] "Read Recipe" [ViewsRecipeImport.swift:101]
- [ ] "ClearList reads the recipe from the page. You can check it before saving." [ViewsRecipeImport.swift:103]
- [ ] "Recipe text" — VoiceOver [ViewsRecipeImport.swift:113]
- [ ] "Continue" [ViewsRecipeImport.swift:115]
- [ ] "Paste the whole recipe. It's read on this device; nothing is sent. You can check it before saving." [ViewsRecipeImport.swift:119]
- [ ] "Choose a Photo" [ViewsRecipeImport.swift:126]
- [ ] "Choose a File" [ViewsRecipeImport.swift:130]
- [ ] "Reading" — VoiceOver on the spinner [ViewsRecipeImport.swift:134]
- [ ] "A PDF or a picture of a recipe. It's read on this device; nothing is sent. Check what was read before saving." [ViewsRecipeImport.swift:136]
- [ ] "No text could be read from that. Try a clearer picture, or paste the text." [ViewsRecipeImport.swift:180]

### New Recipe / Edit Recipe

- [ ] "New Recipe" / "Edit Recipe" [ViewsRecipeEditor.swift:82]
- [ ] "Recipe title" [ViewsRecipeEditor.swift:54]
- [ ] "Servings" [ViewsRecipeEditor.swift:57]
- [ ] "Preparation, minutes" [ViewsRecipeEditor.swift:58]
- [ ] "Cooking, minutes" [ViewsRecipeEditor.swift:59]
- [ ] "Optional" — empty number box [ViewsRecipeEditor.swift:119]
- [ ] "Tags, separated by commas" [ViewsRecipeEditor.swift:65]
- [ ] "Your notes" [ViewsRecipeEditor.swift:67]
- [ ] "Tags can be a cuisine or a kind of meal. Only you see your tags and notes." [ViewsRecipeEditor.swift:70]
- [ ] "Dietary and allergen notes, one a line" [ViewsRecipeEditor.swift:74]
- [ ] "People on a shared plan see these only if you choose to share them." [ViewsRecipeEditor.swift:77]
- [ ] "Ingredients" [ViewsRecipeEditor.swift:144]
- [ ] "e.g. 200 g flour" [ViewsRecipeEditor.swift:132]
- [ ] "Ingredient {number}" — VoiceOver [ViewsRecipeEditor.swift:133]
- [ ] "Add Ingredient" [ViewsRecipeEditor.swift:140]
- [ ] "Method" [ViewsRecipeEditor.swift:188]
- [ ] "Step {number}" [ViewsRecipeEditor.swift:155]
- [ ] "Minutes" [ViewsRecipeEditor.swift:166]
- [ ] "Someone needed" [ViewsRecipeEditor.swift:167]
- [ ] "Not said" [ViewsRecipeEditor.swift:168]
- [ ] "Yes" [ViewsRecipeEditor.swift:169]
- [ ] "No, it waits" [ViewsRecipeEditor.swift:170]
- [ ] "Equipment, e.g. oven" [ViewsRecipeEditor.swift:173]
- [ ] "Equipment for step {number}" — VoiceOver [ViewsRecipeEditor.swift:175]
- [ ] "Add Step" [ViewsRecipeEditor.swift:184]
- [ ] "Can start right away" [UtilitiesStepOrder.swift:145]
- [ ] "Starts after step {numbers}" / "Starts after steps {numbers}" [UtilitiesStepOrder.swift:145]
- [ ] "Can be done at the same time as step {number}" [UtilitiesStepOrder.swift:148]
- [ ] "Usual order: after step {number}" [UtilitiesStepOrder.swift:149]
- [ ] "Also wait for step {numbers}" / "Also wait for steps {numbers}" [UtilitiesStepOrder.swift:150]
- [ ] "Suggested: {Also wait for step …}" [ViewsRecipeEditor.swift:271]
- [ ] "{list} and {last number}" — how step numbers are joined [UtilitiesStepOrder.swift:141]
- [ ] "Step {later} starts after step {earlier}, so it has to stay below it. Change “Can start after…” to move it." [UtilitiesStepOrder.swift:153]
- [ ] "Can start after…" [ViewsRecipeEditor.swift:222]
- [ ] "Open" / "Closed" — VoiceOver state of that control [ViewsRecipeEditor.swift:232]
- [ ] "Already done first, through another step" [ViewsRecipeEditor.swift:246]
- [ ] "Move Up" / "Move Down" [ViewsRecipeEditor.swift:291–292]
- [ ] "More for {Ingredient/Step number}" — VoiceOver [ViewsRecipeEditor.swift:298]
- [ ] "That's too long to save. Shorten it and try again." [ViewsRecipeEditor.swift:305]

### Recipe page

- [ ] "Recipe" — screen title [ViewsRecipePage.swift:147]
- [ ] "Recipe Not Available" / "It was deleted." [ViewsRecipePage.swift:134]
- [ ] "Recipe Too Large" [ViewsRecipePage.swift:140]
- [ ] "This recipe is too long to open here." [ViewsRecipePage.swift:141]
- [ ] "Opening the recipe" — VoiceOver [ViewsRecipePage.swift:143]
- [ ] "Its author hasn't added the details." [ViewsRecipePage.swift:175]
- [ ] "Show Picture" [ViewsRecipePage.swift:63]
- [ ] "Loads from {website}" [ViewsRecipePage.swift:65]
- [ ] "The picture couldn't be loaded." [ViewsRecipePage.swift:75]
- [ ] "By {names}" [ViewsRecipePage.swift:360]
- [ ] "Original recipe on {website}" — VoiceOver [ViewsRecipePage.swift:365]
- [ ] "Servings: {number}" [ViewsRecipePage.swift:376]
- [ ] "Scaled from {number}. Cooking times and tin sizes don't change." [ViewsRecipePage.swift:382]
- [ ] "Makes: {text}" / "Servings not stated" [ViewsRecipePage.swift:386]
- [ ] "Preparation" [ViewsRecipePage.swift:390]
- [ ] "Cooking" [ViewsRecipePage.swift:393]
- [ ] "Add Ingredients to a List" [ViewsRecipePage.swift:206]
- [ ] "Add to Meal Plan" [ViewsRecipePage.swift:210]
- [ ] "Ingredients" [ViewsRecipePage.swift:422]
- [ ] "No ingredients listed" [ViewsRecipePage.swift:402]
- [ ] "As written: {original text}" [ViewsRecipePage.swift:414]
- [ ] "Amount unclear, so not scaled" [ViewsRecipePage.swift:416]
- [ ] "Method" [ViewsRecipePage.swift:447]
- [ ] "No method listed" [ViewsRecipePage.swift:430]
- [ ] "Dietary and allergens" [ViewsRecipePage.swift:473]
- [ ] "The recipe says: {note}" / "Your note: {note}" / "The author's note: {note}" [ViewsRecipePage.swift:455]
- [ ] "Its author has notes they haven't shared." [ViewsRecipePage.swift:460]
- [ ] "Unknown. There's no dietary or allergen information for this recipe." [ViewsRecipePage.swift:463]
- [ ] "ClearList doesn't check for allergens. Check the labels yourself." [ViewsRecipePage.swift:466]
- [ ] "Your tags and notes" [ViewsRecipePage.swift:229]
- [ ] "Favourite" — VoiceOver [ViewsRecipePage.swift:283]
- [ ] "More options" — VoiceOver [ViewsRecipePage.swift:298]
- [ ] "Edit Recipe…" [ViewsRecipePage.swift:289]
- [ ] "Delete Recipe…" [ViewsRecipePage.swift:292]
- [ ] "Delete “{recipe title}”?" [ViewsRecipePage.swift:248]
- [ ] "Delete Recipe" [ViewsRecipePage.swift:249]
- [ ] "Meals that use it keep their names." [ViewsRecipePage.swift:252]
- [ ] "Not deleted. It's shared on a plan, so ClearList needs a connection to take it off. {error}" [ViewsRecipePage.swift:339]
- [ ] "This recipe changed on another device. Which should people on your plans see?" [ViewsRecipePage.swift:306]
- [ ] "Keep This One" [ViewsRecipePage.swift:308]
- [ ] "Use the Other One" [ViewsRecipePage.swift:310]

### Recipe sharing error messages

- [ ] "Sharing recipes isn't available yet." [ServicesRecipeSharing.swift:127]
- [ ] "That recipe can't be opened." [ServicesRecipeSharing.swift:128]
- [ ] "Too many changes for now. Try again in an hour." [ServicesRecipeSharing.swift:129]
- [ ] "You've reached the limit of shared recipes." [ServicesRecipeSharing.swift:130]
- [ ] "You can only view this plan." [ServicesRecipeSharing.swift:131]
- [ ] "This recipe changed on another device. Open it to choose which to keep." [ServicesRecipeSharing.swift:132]
- [ ] "You can't do this on this plan." [ServicesRecipeSharing.swift:133]
- [ ] "That didn't go through. Try again." [ServicesRecipeSharing.swift:134]

### Meal plan page

- [ ] "Cook Today's Meal" / "Cook Today's {Breakfast/Lunch/Dinner/Snack}" [ViewsMealPlanPage.swift:146]
- [ ] "That recipe has no steps to follow, or can't be opened now." [ViewsMealPlanPage.swift:188]
- [ ] "A recipe that can't be opened, or has no steps, was left out." [ViewsMealPlanPage.swift:189]
- [ ] "{first day} to {last day}" — week heading [ViewsMealPlanPage.swift:212]
- [ ] "Previous week" / "Next week" — VoiceOver [ViewsMealPlanPage.swift:224, 223]
- [ ] "This Week" [ViewsMealPlanPage.swift:234]
- [ ] "Today, {day}" [ViewsMealPlanPage.swift:267]
- [ ] "Add Meal" [ViewsMealPlanPage.swift:257]
- [ ] "Add a meal on {day}" — VoiceOver [ViewsMealPlanPage.swift:260]
- [ ] "Nothing planned" [ViewsMealPlanPage.swift:263]
- [ ] "1 serving" / "{count} servings" [ViewsMealPlanPage.swift:275]
- [ ] "You cook" / "{name} cooks" / "Eaten" [ViewsMealPlanPage.swift:276]
- [ ] "Private recipe" — meal whose recipe you can't read [ServicesMealPlanner.swift:22]
- [ ] "Change…" [ViewsMealPlanPage.swift:295]
- [ ] "Move a Day Earlier" [ViewsMealPlanPage.swift:296]
- [ ] "Move a Day Later" [ViewsMealPlanPage.swift:297]
- [ ] "Remove…" [ViewsMealPlanPage.swift:298]
- [ ] "More for {meal}" — VoiceOver [ViewsMealPlanPage.swift:302]
- [ ] "Remove this meal?" [ViewsMealPlanPage.swift:100]
- [ ] "Remove Meal" [ViewsMealPlanPage.swift:102]
- [ ] "Shopping" [ViewsMealPlanPage.swift:330]
- [ ] "Make Shopping List…" / "Update Shopping List…" [ViewsMealPlanPage.swift:330]
- [ ] "Plan a meal from a recipe to make a shopping list from it." [ViewsMealPlanPage.swift:341]
- [ ] "Tasks, People and Budget" [ViewsMealPlanPage.swift:196]
- [ ] "Edit Project…" [ViewsMealPlanPage.swift:199]
- [ ] "Share…" [ViewsMealPlanPage.swift:202]
- [ ] "Open as List" [ViewsMealPlanPage.swift:204]
- [ ] "More options" — VoiceOver [ViewsMealPlanPage.swift:209]

### Add Meal / Replace Meal

- [ ] "Add Meal" / "Replace Meal" [ViewsMealSheets.swift:110]
- [ ] "Replace" [ViewsMealSheets.swift:119]
- [ ] "Add from" [ViewsMealSheets.swift:152]
- [ ] "Recipes" / "Favourites" / "By Name" [ViewsMealSheets.swift:65]
- [ ] "Meal name, e.g. Leftovers" [ViewsMealSheets.swift:158]
- [ ] "Search recipes" [ViewsMealSheets.swift:166]
- [ ] "No favourites yet." / "No recipes here." [ViewsMealSheets.swift:168]
- [ ] "Plan" [ViewsMealSheets.swift:192]
- [ ] "New meal plan" [ViewsMealSheets.swift:194]
- [ ] "Meal plan" — name given to a new plan [ViewsMealSheets.swift:218]
- [ ] "Day" [ViewsMealSheets.swift:199]
- [ ] "Meal" [ViewsMealSheets.swift:202]
- [ ] "Breakfast" / "Lunch" / "Dinner" / "Snack" / "Other" [ViewsMealSheets.swift:20]
- [ ] "Servings: as written" / "Servings: {number}" [ViewsMealSheets.swift:40]

### Sharing a recipe question

- [ ] "What can people on this plan see?" [ViewsMealSheets.swift:260]
- [ ] "Keep It Private" [ViewsMealSheets.swift:261]
- [ ] "Share the Recipe" [ViewsMealSheets.swift:262]
- [ ] "Share With My Dietary Notes" [ViewsMealSheets.swift:263]
- [ ] "Private: others see “Private recipe”. You can change this later from the meal." [ViewsMealSheets.swift:264]

### Meal sheet and Repeat

- [ ] "Meal" — title [ViewsMealSheets.swift:368]
- [ ] "Meal Not Available" / "It was removed." [ViewsMealSheets.swift:299]
- [ ] "Others can see" [ViewsMealSheets.swift:329]
- [ ] "Nothing" / "The recipe" / "The recipe and my dietary notes" [ServicesRecipeSharing.swift:31]
- [ ] "Who cooks" [ViewsMealSheets.swift:346]
- [ ] "Nobody" [ViewsMealSheets.swift:347]
- [ ] "Replace…" [ViewsMealSheets.swift:357]
- [ ] "Repeat on Other Days…" [ViewsMealSheets.swift:359]
- [ ] "Open Recipe" [ViewsMealSheets.swift:404]
- [ ] "Its recipe is private, or no longer there." [ViewsMealSheets.swift:395]
- [ ] "Remove this meal?" [ViewsMealSheets.swift:383]
- [ ] "Remove Meal" [ViewsMealSheets.swift:384]
- [ ] "Repeat" — title [ViewsMealSheets.swift:466]

### Start cooking: choosing and planning

- [ ] "Cooking" [ViewsCookingEntry.swift:107]
- [ ] "Looking for a session" [ViewsCookingEntry.swift:109]
- [ ] "Cooking Stopped" [ViewsCookingEntry.swift:100]
- [ ] "No Recipes" [ViewsCookingEntry.swift:168]
- [ ] "Save a recipe first, then start cooking it from here." [ViewsCookingEntry.swift:169]
- [ ] "Choose a recipe" [ViewsCookingEntry.swift:185]
- [ ] "Plan" — title of the review screen [ViewsCookingEntry.swift:300]
- [ ] "1 serving" / "{count} servings" [ViewsCookingEntry.swift:311]
- [ ] "Serve at" [ViewsCookingEntry.swift:317]
- [ ] "Suggested: the soonest this plan allows." [ViewsCookingEntry.swift:323]
- [ ] "Start at" [ViewsCookingEntry.swift:325]
- [ ] "That's too soon. The plan ends {duration} after it." [ViewsCookingEntry.swift:327]
- [ ] "Cooking: {names}" [ViewsCookingEntry.swift:341]
- [ ] "You" / "Someone" [UtilitiesCookSession.swift:415–416]
- [ ] "Everyone on this project sees the steps and ingredients." [UtilitiesCookSession.swift:421]
- [ ] "{recipe} has no steps." [ViewsCookingEntry.swift:354]
- [ ] "For a schedule" [ViewsCookingEntry.swift:363]
- [ ] "For this time only. Your recipe isn't changed." [ViewsCookingEntry.swift:365]
- [ ] "Minutes" [ViewsCookingEntry.swift:384]
- [ ] "Use {duration}" — suggested time [ViewsCookingEntry.swift:396]
- [ ] "Needs someone there" / "Hands on" / "Just waiting" [ViewsCookingEntry.swift:401–403]
- [ ] "What you have" [ViewsCookingEntry.swift:424]
- [ ] "{Equipment}: {count}" [ViewsCookingEntry.swift:416]
- [ ] "{count} steps need the {equipment} and there is 1, so some take turns." / "…there are {number}, so some take turns." [UtilitiesCookSession.swift:470]
- [ ] "In this order" [ViewsCookingEntry.swift:450]
- [ ] "Waiting" [ViewsCookingEntry.swift:442]
- [ ] "Some steps have no time, so there is no schedule. You can still cook step by step." [UtilitiesCookSession.swift:428]
- [ ] "These steps can't be put into a schedule. You can still cook step by step." [UtilitiesCookSession.swift:429]
- [ ] "A step needs more of the {equipment} than you have." [UtilitiesCookSession.swift:476]
- [ ] "There are more than {number} steps." [UtilitiesCookSession.swift:477]
- [ ] "Some steps wait for each other." [UtilitiesCookSession.swift:478]
- [ ] "Some steps don't say clearly what they wait for." [UtilitiesCookSession.swift:479]
- [ ] "Add the times to cook together. Step by step stays on this phone." [ViewsCookingEntry.swift:461]
- [ ] "Cook Together" [UtilitiesCookSession.swift:404]
- [ ] "Start Cooking" [UtilitiesCookSession.swift:403]
- [ ] "Cook Step by Step" [UtilitiesCookSession.swift:405]
- [ ] "about {quantity}" — rounded ingredient amount [UtilitiesCookSession.swift:97]
- [ ] "(optional)" — after an optional ingredient [UtilitiesCookSession.swift:102]

### Cooking screen

- [ ] "Cooking" / "Cooking Together" [ViewsCookingScreen.swift:121]
- [ ] "Cooking {recipe names}" — bar to get back to cooking [ViewsCookingEntry.swift:547]
- [ ] "Back to cooking" — VoiceOver on that bar [ViewsCookingEntry.swift:562]
- [ ] "You're already cooking this. End it to cook something else." [ViewsCookingScreen.swift:189]
- [ ] "Not up to date. Your taps are saved here and sent when you're back online." [UtilitiesCookSession.swift:425]
- [ ] "Not up to date. Reconnect to see the latest." [UtilitiesCookSession.swift:426]
- [ ] "You're watching. Only people who can edit the project can tap." [UtilitiesCookSession.swift:424]
- [ ] "Serving at {time}" [ViewsCookingScreen.swift:196]
- [ ] "The plan ends {duration} after the serving time." [ViewsCookingScreen.swift:215]
- [ ] "1 step was due to start by now." / "{count} steps were due to start by now." [ViewsCookingScreen.swift:218]
- [ ] "Time's up. Check the food." [UtilitiesCookSession.swift:419]
- [ ] "Timer paused, {time left}" — VoiceOver [ViewsCookingScreen.swift:254]
- [ ] "Timer, {time left}" — VoiceOver [ViewsCookingScreen.swift:255]
- [ ] "under a minute left" / "about {duration} left" [UtilitiesCookSession.swift:450–451]
- [ ] "1 hour" / "{count} hours" / "1 minute" / "{count} minutes" — durations [UtilitiesCookSession.swift:459]
- [ ] "Waiting" [ViewsCookingScreen.swift:266]
- [ ] "By {name}" — who finished a step [ViewsCookingScreen.swift:277]
- [ ] "Yours" / "{name} has it" [ViewsCookingScreen.swift:278]
- [ ] "Suggested for you" / "Suggested for {name}" [ViewsCookingScreen.swift:281]
- [ ] "Next" — card heading [ViewsCookingScreen.swift:285]
- [ ] "Planned for {time}" [ViewsCookingScreen.swift:292]
- [ ] "Start Timer" [UtilitiesCookSession.swift:406]
- [ ] "Start Anyway" [UtilitiesCookSession.swift:408]
- [ ] "Not Done" [UtilitiesCookSession.swift:412]
- [ ] "This was suggested for {name}. Take it on?" [ViewsCookingScreen.swift:362]
- [ ] "{name} marked this done. Mark it not done?" [ViewsCookingScreen.swift:359]
- [ ] "{name} has this step. Change it?" [ViewsCookingScreen.swift:360]
- [ ] "The {equipment and equipment} is already in use." [ViewsCookingScreen.swift:370]
- [ ] "Start anyway?" [ViewsCookingScreen.swift:371]
- [ ] "Undo Done: {step text}" [ViewsCookingScreen.swift:395]
- [ ] "Timers" [ViewsCookingScreen.swift:406]
- [ ] "Paused" [ViewsCookingScreen.swift:419]
- [ ] "Shows this step" — VoiceOver hint [ViewsCookingScreen.swift:423]
- [ ] "Everyone" [ViewsCookingScreen.swift:432]
- [ ] "Left the project" [ViewsCookingScreen.swift:439]
- [ ] "Doing: {step}" [ViewsCookingScreen.swift:439]
- [ ] "Next: {step}" [ViewsCookingScreen.swift:440]
- [ ] "Nothing in hand" [ViewsCookingScreen.swift:440]
- [ ] "{count} done" [ViewsCookingScreen.swift:437]
- [ ] "All steps · {done} of {total} done" [ViewsCookingScreen.swift:455]
- [ ] "Every step is marked done." [UtilitiesCookSession.swift:420]
- [ ] "Waits for an earlier step" / "Can start" / "Timer running" [UtilitiesCookSession.swift:433–435]
- [ ] "Actions for step {number}" — VoiceOver [ViewsCookingScreen.swift:502]
- [ ] "Serving Time…" [ViewsCookingScreen.swift:526]
- [ ] "Show My Current Step" [ViewsCookingScreen.swift:529]
- [ ] "End Cooking" [UtilitiesCookSession.swift:413]
- [ ] "End for Everyone" [UtilitiesCookSession.swift:414]
- [ ] "Stop on This Phone" [ViewsCookingScreen.swift:538]
- [ ] "More options" — VoiceOver [ViewsCookingScreen.swift:543]
- [ ] "End cooking for everyone?" / "End cooking?" [ViewsCookingScreen.swift:135]
- [ ] "Timers stop and their alerts are removed." [ViewsCookingScreen.swift:140]
- [ ] "Serve at" [ViewsCookingScreen.swift:550]
- [ ] "Serving Time" [ViewsCookingScreen.swift:554]
- [ ] "Cooking" — alert title [ViewsCookingScreen.swift:145]

### Cooking messages (stopped or could not share)

- [ ] "You're no longer on this project, so cooking has stopped here. Taps that hadn't been sent were discarded." [UtilitiesCookSession.swift:422]
- [ ] "You can now only watch. Taps that hadn't been sent were discarded." [UtilitiesCookSession.swift:423]
- [ ] "This cooking session has ended." [UtilitiesCookSession.swift:427]
- [ ] "Cooking together isn't available yet. You can still cook on this phone." [UtilitiesCookSession.swift:389]
- [ ] "Cooking together needs a shared project." [UtilitiesCookSession.swift:390]
- [ ] "Someone chosen to cook can no longer edit this project. Try again." [UtilitiesCookSession.swift:391]
- [ ] "That's too many for today. Try again tomorrow, or cook on this phone." [UtilitiesCookSession.swift:392]
- [ ] "These recipes are too long to cook together. You can still cook on this phone." [UtilitiesCookSession.swift:393]
- [ ] "Couldn't reach ClearList. Check your connection and try again." [UtilitiesCookSession.swift:394]

### Cooking timer notification

- [ ] "Cooking timer" [UtilitiesCookSession.swift:417]
- [ ] "A timer is up. Check the food." [UtilitiesCookSession.swift:418]

### Siri and Shortcuts: cooking timer

- [ ] "Cooking Timer" [AppIntentsCookingTimerIntent.swift:30]
- [ ] "Pause, resume or finish the cooking step you're on." [AppIntentsCookingTimerIntent.swift:31]
- [ ] "Cooking" — category name [AppIntentsCookingTimerIntent.swift:31]
- [ ] "Cooking Action" [AppIntentsCookingTimerIntent.swift:15]
- [ ] "Action" [AppIntentsCookingTimerIntent.swift:34]
- [ ] "Pause" / "Resume" / "Done" — the action choices [AppIntentsCookingTimerIntent.swift:17]
- [ ] "Cooking isn't turned on in ClearList." [AppIntentsCookingTimerIntent.swift:39]
- [ ] "Nothing is cooking." [AppIntentsCookingTimerIntent.swift:42]
- [ ] "There's nothing to {pause/resume/done} right now." [AppIntentsCookingTimerIntent.swift:42]
- [ ] "Paused." [AppIntentsCookingTimerIntent.swift:49]
- [ ] "Resumed." [AppIntentsCookingTimerIntent.swift:50]
- [ ] "Marked done." [AppIntentsCookingTimerIntent.swift:51]

### Hints on shopping and meal suggestions (what's likely at home)

- [ ] "Bought {today / yesterday / N days ago}" [UtilitiesKitchen.swift:56]
- [ ] "Usually at home, last bought {when}" [UtilitiesKitchen.swift:57]
- [ ] "today" / "yesterday" / "{count} days ago" [UtilitiesKitchen.swift:64]
- [ ] "Uses more of the {ingredients} you bought {when}" [UtilitiesKitchen.swift:117]
- [ ] "today" / "yesterday" / "{count} days ago" / "{count} weeks ago" / "{count} months ago" — how old a price is [UtilitiesKitchen.swift:189]
- [ ] "You may have this: {quantity, }noted {when}" [UtilitiesPantry.swift:93]
- [ ] "noted {when}, so it may be gone" — old entries [UtilitiesPantry.swift:82]
- [ ] "noted {when}" [UtilitiesPantry.swift:82]

### What’s at Home

- [ ] "What’s at Home" [ViewsPantry.swift:47]
- [ ] "Nothing noted yet. Add what you have, and shopping lists made from your meals will say “You may have this”." [ViewsPantry.swift:25]
- [ ] "Add Something" [ViewsPantry.swift:31]
- [ ] "This is only what you have noted, kept on this device. Check before you rely on it." [ViewsPantry.swift:38]
- [ ] "{quantity} · {noted …}" — line under each item [UtilitiesPantry.swift:88]
- [ ] "Still Have It" [ViewsPantry.swift:82]
- [ ] "Change…" [ViewsPantry.swift:85]
- [ ] "More for {item}" — VoiceOver [ViewsPantry.swift:94]
- [ ] "Add to Home" [ViewsPantry.swift:147]
- [ ] "Change" — title when editing [ViewsPantry.swift:147]
- [ ] "What is it? e.g. rice" [ViewsPantry.swift:134]
- [ ] "How much, e.g. 500 g (optional)" [ViewsPantry.swift:137]
- [ ] "Noted on" [ViewsPantry.swift:140]

## Projects

### New Project / Edit Project

- [ ] "New Project" / "Edit Project" [ViewsNewProjectSheet.swift:95]
- [ ] "Project name" [ViewsNewProjectSheet.swift:45]
- [ ] "Type" [ViewsNewProjectSheet.swift:49]
- [ ] "General" / "Trip" / "Dinner party" / "Meal plan" [ModelsProject.swift:31]
- [ ] "Set a date" [ViewsNewProjectSheet.swift:62]
- [ ] "Date" [ViewsNewProjectSheet.swift:66]
- [ ] "Budget (optional)" [ViewsNewProjectSheet.swift:73]
- [ ] "Currency" [ViewsNewProjectSheet.swift:82]
- [ ] "Enter an amount above zero." [ViewsNewProjectSheet.swift:88]
- [ ] "Create" [ViewsNewProjectSheet.swift:104]
- [ ] "{project name} is saved outside the group. {error}" [ViewsNewProjectSheet.swift:155]

### Project page

- [ ] "Review Project" [ViewsProjectPage.swift:134]
- [ ] "Overview" [ViewsProjectPage.swift:256]
- [ ] "Next step" [ViewsProjectPage.swift:221]
- [ ] "Add a task to get started" [ViewsProjectPage.swift:232]
- [ ] "Everything left is waiting for approval" / "All done" [ViewsProjectPage.swift:233]
- [ ] "Overdue" [ViewsProjectPage.swift:264]
- [ ] "Due today" [ViewsProjectPage.swift:265]
- [ ] "Due {date}" / "Due later" [ViewsProjectPage.swift:265]
- [ ] "No date" [ViewsProjectPage.swift:267]
- [ ] "yours" — after the date, e.g. "Overdue · yours" [ViewsProjectPage.swift:270]
- [ ] "nobody has it yet" [ViewsProjectPage.swift:271]
- [ ] "{name} has it" / "someone else has it" [ViewsProjectPage.swift:264]
- [ ] "{done} of {total} done" [ViewsProjectPage.swift:234]
- [ ] "{count} waiting for approval" [ViewsProjectPage.swift:235]
- [ ] "Progress, {progress text}" — VoiceOver [ViewsProjectPage.swift:253]
- [ ] "Tasks" [ViewsProjectPage.swift:277]
- [ ] "Add a task…" [ViewsProjectPage.swift:283]
- [ ] "Nobody" — removes who's doing a task [ViewsProjectPage.swift:312]
- [ ] "Who's doing {task}" — VoiceOver [ViewsProjectPage.swift:316]
- [ ] "{task}, details" — VoiceOver [ViewsProjectPage.swift:308]
- [ ] "Collect" / "Uncollect" — ticking a task [ViewsProjectPage.swift:324]
- [ ] "Suggested" [ViewsProjectPage.swift:376]
- [ ] "Invite guests" / "Ask about diets and allergies" / "Plan the menu" / "Shop for food and drink" / "Tidy up and set the table" / "Cook" — dinner party suggested tasks [ModelsProject.swift:51]
- [ ] "Choose meals for the week" / "Check what's in the cupboard" / "Write the shopping list" / "Shop" / "Prepare ahead" — meal plan suggested tasks [ModelsProject.swift:53]
- [ ] "Add {task}" — VoiceOver [ViewsProjectPage.swift:367]
- [ ] "Hide Suggestions" [ViewsProjectPage.swift:371]
- [ ] "Who has what" [ViewsProjectPage.swift:400]
- [ ] "{count} to do · {count} done · {count} overdue" [ViewsProjectPage.swift:374]
- [ ] "You" / "Member" [ViewsProjectPage.swift:390]
- [ ] "1 task has nobody yet" / "{count} tasks have nobody yet" [ViewsProjectPage.swift:396]
- [ ] "Budget" / "Spending" — section header [ViewsProjectPage.swift:407]
- [ ] "{amount} left" [ViewsProjectPage.swift:400]
- [ ] "{amount} over budget" [ViewsProjectPage.swift:401]
- [ ] "{amount} spent of {amount}" [ViewsProjectPage.swift:404]
- [ ] "Spent {amount} · planned {amount}" [ViewsProjectPage.swift:423]
- [ ] "1 cost has no known amount and isn't counted." / "{count} costs have no known amount and aren't counted." [ViewsProjectPage.swift:445–431]
- [ ] "Private linked items may have costs that aren't shown here." [ViewsProjectPage.swift:448]
- [ ] "Spending in other currencies isn't taken off the budget." [ViewsProjectPage.swift:450]
- [ ] "Linked" [ViewsProjectPage.swift:470]
- [ ] "Add Link" [ViewsProjectPage.swift:465]
- [ ] "Private item" [ViewsProjectPage.swift:476]
- [ ] "Deleted item" [ViewsProjectPage.swift:80]
- [ ] "Item" — linked thing with no name [ViewsProjectPage.swift:81]
- [ ] "Menu" / "Shopping" / "Preparation" / "Responsibilities" / "Expenses" / "Itinerary" / "Other" — what a link is for [ModelsProject.swift:61]
- [ ] "Trip" / "List" / "Recipe" — kind of linked thing [ViewsProjectPage.swift:93]
- [ ] " · on this device only" [ViewsProjectPage.swift:88]
- [ ] "Remove Link" [ViewsProjectPage.swift:499]
- [ ] "More for {item}" — VoiceOver [ViewsProjectPage.swift:503]
- [ ] "Edit Project…" [ViewsProjectPage.swift:200]
- [ ] "Ask ClearList…" [ViewsProjectPage.swift:207]
- [ ] "Share…" [ViewsProjectPage.swift:210]
- [ ] "Open as List" [ViewsProjectPage.swift:212]
- [ ] "More options" — VoiceOver [ViewsProjectPage.swift:217]

### Banner on a list that used to be a project

- [ ] "This was a project. Another version of ClearList changed it." [ViewsProjectPage.swift:540]
- [ ] "Make It a Project Again" [ViewsProjectPage.swift:543]
- [ ] "Not Now" [ViewsProjectPage.swift:550]

### Add Link sheet

- [ ] "Add Link" [ViewsProjectLinkSheet.swift:102]
- [ ] "As" — picks what the link is for [ViewsProjectLinkSheet.swift:46]
- [ ] "A link doesn't give anyone access. People who can't open it see only that a private item is linked." [ViewsProjectLinkSheet.swift:52]
- [ ] "Lists and trips" [ViewsProjectLinkSheet.swift:66]
- [ ] "No lists or trips to link." [ViewsProjectLinkSheet.swift:57]
- [ ] "Trip" / "List" [ViewsProjectLinkSheet.swift:60]
- [ ] "Recipe" [ViewsProjectLinkSheet.swift:75]
- [ ] "Recipes" [ViewsProjectLinkSheet.swift:87]

### Project link error messages

- [ ] "Links aren't available yet. Update ClearList and try again later." [ServicesProjectLinks.swift:98]
- [ ] "You can only view this project." [ServicesProjectLinks.swift:99]
- [ ] "That can't be linked. You may no longer have it." [ServicesProjectLinks.swift:100]
- [ ] "A folder or a project can't be linked." [ServicesProjectLinks.swift:101]
- [ ] "A project holds up to {number} links." [ServicesProjectLinks.swift:102]
- [ ] "You can't do this on this project." [ServicesProjectLinks.swift:103]
- [ ] "That didn't go through. Try again." [ServicesProjectLinks.swift:104]

### Review Project (dinner party)

- [ ] "Review Project" [ViewsDinnerReview.swift:64]
- [ ] "Name, e.g. Dinner on Saturday" [ViewsDinnerReview.swift:93]
- [ ] "Set a date" [ViewsDinnerReview.swift:95]
- [ ] "Date" [ViewsDinnerReview.swift:101]
- [ ] "Dinner at" [ViewsDinnerReview.swift:104]
- [ ] "Time" [ViewsDinnerReview.swift:228]
- [ ] "For {number}" / "How many, if you like" — guest count [ViewsDinnerReview.swift:107]
- [ ] "The number is used to scale recipes you add here. It isn't saved." [ViewsDinnerReview.swift:113]
- [ ] "Menu" [ViewsDinnerReview.swift:140]
- [ ] "Dish" [ViewsDinnerReview.swift:122]
- [ ] "Cooked by" [ViewsDinnerReview.swift:125]
- [ ] "Recipe note: {note}" [ViewsDinnerReview.swift:127]
- [ ] "Add Dish" [ViewsDinnerReview.swift:131]
- [ ] "Add From Recipes" [ViewsDinnerReview.swift:136]
- [ ] "ClearList doesn't keep anyone's allergies or diet, and can't say a dish is safe. Recipes keep their own notes." [ViewsDinnerReview.swift:143]
- [ ] "Shopping" [ViewsDinnerReview.swift:160]
- [ ] "e.g. 500 g mince" [ViewsDinnerReview.swift:153]
- [ ] "Price, if you know it" [ViewsDinnerReview.swift:155]
- [ ] "Add Item" [ViewsDinnerReview.swift:158]
- [ ] "Preparation" [ViewsDinnerReview.swift:190]
- [ ] "What to do" [ViewsDinnerReview.swift:170]
- [ ] "At a set time" [ViewsDinnerReview.swift:173]
- [ ] "On the day" / "The day before" / "{count} days before" [ViewsDinnerReview.swift:176]
- [ ] "At {time}. Set a date to keep the time." [ViewsDinnerReview.swift:180]
- [ ] "Done by" [ViewsDinnerReview.swift:185]
- [ ] "Add Step" [ViewsDinnerReview.swift:188]
- [ ] "Nobody yet" [ViewsDinnerReview.swift:258]
- [ ] "Remove this {dish/item/step}" — VoiceOver [ViewsDinnerReview.swift:248]
- [ ] "Budget" [ViewsDinnerReview.swift:199]
- [ ] "Prices entered: {amount}" [ViewsDinnerReview.swift:201]
- [ ] "Over budget by {amount}" / "Left in the budget: {amount}" [ViewsDinnerReview.swift:203]
- [ ] "{count} item has no price." / "{count} items have no price." [ViewsDinnerReview.swift:205]
- [ ] "Enter amounts above zero, or leave them empty." [ViewsDinnerReview.swift:325]
- [ ] "Give the dinner a name." [ViewsDinnerReview.swift:331]
- [ ] "A saved row needs its name. To remove one, do it on its list." [ViewsDinnerReview.swift:332]
- [ ] "Set a date to keep the preparation times." [ViewsDinnerReview.swift:333]
- [ ] "That is more than one dinner can hold. Take some out." [ViewsDinnerReview.swift:334]
- [ ] "Saved" — alert title [ViewsDinnerReview.swift:78]

### Messages after saving a dinner party

- [ ] "Others on this project see these changes as they sync, and they can't be taken back from here." [ServicesDinnerPlanWriter.swift:139]
- [ ] "The new shopping list is only yours until you share it." [ServicesDinnerPlanWriter.swift:140]
- [ ] "Nothing was saved." — followed by the reason [ServicesDinnerPlanWriter.swift:105]
- [ ] "The dinner party wasn't saved. An empty shopping list, {list name}, stays linked to the project." [ServicesDinnerPlanWriter.swift:148]
- [ ] "This project isn't there any more." [ServicesDinnerPlanWriter.swift:167]
- [ ] "You can only view this project." [ServicesDinnerPlanWriter.swift:168]
- [ ] "This project's rules don't let you add to it." [ServicesDinnerPlanWriter.swift:170]
- [ ] "You can't add to {list name}." [ServicesDinnerPlanWriter.swift:179]
- [ ] "Shopping for {dinner name}" — name of the new list [ServicesDinnerPlanWriter.swift:185]

## Notifications and widgets

### List widget

- [ ] "List" — name in the widget gallery [ClearlistWidget.swift:73]
- [ ] "Your list at a glance, with ticking." — gallery description [ClearlistWidget.swift:74]
- [ ] "Add items in ClearList" — when the list has no items [ClearlistWidgetViews.swift:520]
- [ ] "All done" — Lock Screen rectangle, when nothing is left [ClearlistWidgetViews.swift:422]
- [ ] "in {group}" — under a list's name when choosing which list to show [SelectListIntent.swift:25]
- [ ] "Style" — widget setting [SelectListIntent.swift:60]
- [ ] "Hide on Lock Screen" — widget setting [SelectListIntent.swift:64]
- [ ] "{n} left" — items-left count; shows "Done" when none are [UtilitiesWidgetModels.swift:105]

### Today widget

- [ ] "Today" — gallery name [TodayWidget.swift:86]
- [ ] "What's due, yours and next, across lists." — gallery description [TodayWidget.swift:87]
- [ ] "Today" — heading [TodayWidget.swift:94]
- [ ] "Next" — label over the next plan [TodayWidget.swift:95]
- [ ] "Due" — section label [TodayWidget.swift:96]
- [ ] "Yours" — section label [TodayWidget.swift:97]
- [ ] "Shopping" — section label [TodayWidget.swift:98]
- [ ] "Nothing due today" [TodayWidget.swift:99]
- [ ] "Open ClearList to sync lists" — when the widget has no lists yet [TodayWidget.swift:100]
- [ ] "{n} due · {n} yours" — count summary [TodayWidget.swift:104]

### Folder widget

- [ ] "Folder" — gallery name [GroupWidget.swift:69]
- [ ] "A folder's lists and what's left." — gallery description [GroupWidget.swift:70]
- [ ] "Make a folder in ClearList to see it here" — when there are no folders [GroupWidget.swift:77]
- [ ] "No lists in this folder yet" [GroupWidget.swift:78]
- [ ] "Folder" — name of the choice in the widget editor [SelectGroupIntent.swift:20]
- [ ] "Select Folder" — title of the choice [SelectGroupIntent.swift:50]
- [ ] "Choose which folder to display in the widget." [SelectGroupIntent.swift:51]
- [ ] "Folder" — label of the choice [SelectGroupIntent.swift:53]
- [ ] "Style" — widget setting [SelectGroupIntent.swift:57]
- [ ] "Hide on Lock Screen" — widget setting [SelectGroupIntent.swift:60]

### Chores widget

- [ ] "Chores" — gallery name [ChoresWidget.swift:115]
- [ ] "Approve ticks, or tick off your chores." — gallery description [ChoresWidget.swift:116]
- [ ] "Show" — widget setting for which view appears [ChoresWidget.swift:22]
- [ ] "Automatic" / "To Approve" / "My Chores" — the "Show" choices [ChoresWidget.swift:24–26]
- [ ] "To Approve" / "My Chores" — headings [ChoresWidget.swift:123–124]
- [ ] "Approve All" — button when all waiting ticks are on one list [ChoresWidget.swift:126]
- [ ] "Nothing to approve" [ChoresWidget.swift:128]
- [ ] "No chores" [ChoresWidget.swift:129]
- [ ] "1 tick to approve" / "{n} ticks to approve" [ChoresWidget.swift:131]
- [ ] "All chores done" [ChoresWidget.swift:134]
- [ ] "1 chore left" / "{n} chores left" [ChoresWidget.swift:135–136]
- [ ] "by {name}" — who ticked an item awaiting approval [ChoresWidget.swift:288]

### Smart Inbox widget

- [ ] "Smart Inbox" — gallery name [InboxWidget.swift:55]
- [ ] "How many items need you." — gallery description [InboxWidget.swift:56]
- [ ] "Smart Inbox" — heading on the widget [InboxWidget.swift:63]

### Widget style setting (shared by the widgets)

- [ ] "Style" — setting name [WidgetLook.swift:21]
- [ ] "Match App" / "Native" / "Ledger" / "Tint" / "Soft" / "Compact" — style choices [WidgetLook.swift:23–28]
- [ ] "Hide on Lock Screen" — shared setting [WidgetLook.swift:44]

### Control Centre buttons

- [ ] "Add to List" [ClearlistControls.swift:121]
- [ ] "Open a list ready to add an item." — description [ClearlistControls.swift:122]
- [ ] "Start Shopping" [ClearlistControls.swift:134]
- [ ] "Open your grocery list in Shopping Mode." — description [ClearlistControls.swift:135]
- [ ] "Scan Receipt" [ClearlistControls.swift:146]
- [ ] "Open the receipt scanner." — description [ClearlistControls.swift:147]

### Cooking Live Activity

- [ ] "Cooking" — spoken by VoiceOver for the smallest Dynamic Island icon [CookingLiveActivity.swift:47]
- [ ] "Time's up. Check the food." — when a running timer's card has gone out of date [CookingLiveActivity.swift:67]

### Shopping Live Activity

- [ ] "Shopping · {list}" [ShoppingActivityViews.swift:62]
- [ ] "Combined Shopping · {list}" — when shopping several lists at once [ShoppingActivityViews.swift:62]
- [ ] "{n} left" — under the progress ring [ModelsShoppingActivity.swift:122]
- [ ] "Next: {item}" [ModelsShoppingActivity.swift:136]
- [ ] "All collected" [ModelsShoppingActivity.swift:133]
- [ ] "{collected} of {total} collected" — VoiceOver [ModelsShoppingActivity.swift:139]
- [ ] "Next item: {item}, {collected} of {total} collected" — VoiceOver [ModelsShoppingActivity.swift:140]
- [ ] "All {total} items collected" — VoiceOver; "item" when there is one [ModelsShoppingActivity.swift:142]
- [ ] "Collected" / "Not collected" — VoiceOver, an item row [ShoppingActivityViews.swift:351]

### Event countdown Live Activity

- [ ] "Starts soon · {list}" [EventCountdownActivityWidget.swift:77]
- [ ] "It's time!" — when the countdown ends [EventCountdownActivityWidget.swift:104]

### Trip "next plan" Live Activity

- [ ] "Next: {plan} {time} · " — first line of the Lock Screen card [TripNowNextLiveActivity.swift:167]
- [ ] "leave in {time}" — ends that line [TripNowNextLiveActivity.swift:170]
- [ ] "starts in {time}" — ends that line when there is no leave-by time [TripNowNextLiveActivity.swift:171]
- [ ] "Directions" [TripNowNextLiveActivity.swift:207]

## Watch

### Watch home screen

- [ ] "To Approve ({n})" [WatchCopy.swift:13]
- [ ] "My Chores ({n} left)" [WatchCopy.swift:14]
- [ ] "Next" — label over the next plan [WatchCopy.swift:16]
- [ ] "Other Lists" [WatchCopy.swift:17]
- [ ] "Open ClearList on your iPhone to sync" — when the Watch has no lists [WatchCopy.swift:19]
- [ ] "{n} left" — under each list; "Done" when none are [WatchCopy.swift:27]
- [ ] "Cooking · {position}" — row for the cooking step in progress on the phone [WatchHomeView.swift:119]

### Watch list and shopping screens

- [ ] "Tick Next" [WatchCopy.swift:22]
- [ ] "Add Item" [WatchCopy.swift:24]
- [ ] "1 waiting to send" / "{n} waiting to send" — changes not yet sent [WatchCopy.swift:25]

### Watch approvals screen

- [ ] "Approve" — screen title (also the button, read by VoiceOver with the item name) [WatchCopy.swift:41]
- [ ] "Reject" — VoiceOver reads it with the item name [WatchCopy.swift:42]
- [ ] "1 tick to approve" / "{n} ticks to approve" [WatchCopy.swift:30]
- [ ] "Nothing to approve" [WatchCopy.swift:31]
- [ ] "by {name}" — who ticked the item [WatchCopy.swift:40]

### Watch chores screen

- [ ] "My Chores" — screen title [WatchCopy.swift:15]
- [ ] "No chores" [WatchCopy.swift:32]
- [ ] "All chores done" [WatchCopy.swift:35]
- [ ] "1 chore left" / "{n} chores left" [WatchCopy.swift:36–37]

### Watch sign-in screen

- [ ] "Sign in to see your lists on this watch." [WatchSignInView.swift:20]

### Watch "Join with a Code" screen

- [ ] "Code" — placeholder in the text box [WatchJoinView.swift:20]
- [ ] "Join with a Code" — screen title [WatchJoinView.swift:36]
- [ ] "That code didn't work. Ask for a new one." [WatchStandaloneClient.swift:204]
- [ ] "Too many tries. Wait an hour." [WatchStandaloneClient.swift:205]
- [ ] "Joining with a code isn't available yet." [WatchStandaloneClient.swift:206]

## Siri and Shortcuts

### Show Today action

- [ ] "Show Today" — action name [AppIntentsShowTodayIntent.swift:16]
- [ ] "Open ClearList on what's on today." — description [AppIntentsShowTodayIntent.swift:17]
- [ ] "Lists" — category the action sits under [AppIntentsShowTodayIntent.swift:16]
- [ ] "This isn't turned on in ClearList." [AppIntentsShowTodayIntent.swift:38]
- [ ] "Opening today." [AppIntentsShowTodayIntent.swift:23]

### Open a List action

- [ ] "Open a List" — action name [AppIntentsShowTodayIntent.swift:28]
- [ ] "Open one of your lists in ClearList." — description [AppIntentsShowTodayIntent.swift:29]
- [ ] "List" — the choice it asks for [AppIntentsShowTodayIntent.swift:34]
- [ ] "This isn't turned on in ClearList." [AppIntentsShowTodayIntent.swift:38]
- [ ] "That list isn't on this iPhone any more." [AppIntentsShowTodayIntent.swift:40]
- [ ] "Opening {list}." [AppIntentsShowTodayIntent.swift:44]

## Settings and account

### Settings: Ask ClearList

- [ ] "Ask ClearList" [ViewsHomeAsk.swift:324]
- [ ] "You agreed that questions, and what is shown before you send them, may be shared with Anthropic." [ViewsHomeAsk.swift:326]
- [ ] "Withdraw Agreement" [ViewsHomeAsk.swift:319]
- [ ] "Withdrawn. Ask ClearList will ask you again before anything is sent." [ViewsHomeAsk.swift:304]
- [ ] "ClearList couldn't withdraw it. Check your connection and try again." [ViewsHomeAsk.swift:306]

### Settings: Smart Features and Open ClearList on

- [ ] "Smart Features" — switch [ViewsSettingsView.swift:444]
- [ ] "Adds Ask ClearList, projects, recipes and cooking, more item details, trip suggestions and smarter filing for the Smart Inbox. Your lists don't change, and you can turn this off at any time." — under the switch [ViewsSettingsView.swift:449]
- [ ] "Open ClearList on" — picker [ViewsSettingsView.swift:457]


### Settings: receipt AI

- [ ] "Forget AI Scan Choice" [ViewsSettingsView.swift:783]

### Account

- [ ] "Download My Data" [ViewsAccountDownloadRows.swift:24]

### Settings: lists the AI may see (see Home and lists)

Covered above under "Home and lists", in the "Lists the AI may see" section.
