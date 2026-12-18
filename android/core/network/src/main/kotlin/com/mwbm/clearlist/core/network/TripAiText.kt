package com.mwbm.clearlist.core.network

import java.util.Locale

/**
 * Every user-facing word of the AI trip suggestions (AI trips A1; iOS `TripAIText`, UtilitiesTripAIText.swift), copied
 * verbatim and pinned by `TripAiSourcesTest`: the sheet, the cards, the admin rows and the refusals. This module is JVM-only, so
 * the words are constants here; the screens (A2, A3) show them through `strings.xml` copies pinned to the same Swift. Names and
 * reasons of drafts are never part of a string here: they render verbatim as typed.
 */
public object TripAiText {
    // The sparkle and the sheet
    public const val GENERATE: String = "Suggest Itinerary"
    public const val SHEET_TITLE: String = "Suggest Itinerary"
    public const val AI_SUGGESTION: String = "AI suggestion"
    public const val NOT_CONFIRMED: String = "not confirmed"
    public const val OPENING_HOURS_NOT_CHECKED: String = "Opening hours not checked"
    public const val NEEDS_CHECKING: String = "Needs checking"
    public const val CANCEL: String = "Cancel"
    public const val NEXT: String = "Next"
    public const val DONE: String = "Done"

    // Scope
    public const val SCOPE_WHOLE_TRIP: String = "Whole Trip"
    public const val SCOPE_THIS_STOP: String = "This Stop"
    public const val SCOPE_THIS_DAY: String = "This Day"
    public const val SCOPE_SELECTED_DAYS: String = "Selected Days"
    public const val SCOPE_TOO_MANY_DAYS: String = "Choose up to 7 days."
    public const val SCOPE_TOO_MANY_STOPS: String = "Choose fewer stops. A run can plan up to 10."
    public const val SCOPE_NO_DAYS: String = "There are no days to plan yet. Add dates to the stops first."
    public const val SCOPE_NOTHING_CHOSEN: String = "Choose at least one day."
    public const val SCOPE_TITLE: String = "What should we plan?"
    public const val SCOPE_DAY_PROMPT: String = "Day"
    public const val SCOPE_DAYS_HEADER: String = "Days"
    public const val WAITING_TO_SYNC: String = "Waiting for your changes to sync"
    public const val FIX_STOPS_TITLE: String = "Some stops need dates or a place"
    public const val FIX_STOPS_DETAIL: String = "Add dates and a place to these stops so suggestions fit the right days."
    public const val FIX_STOP: String = "Edit Details"
    public const val SYNCING_NOTE: String = "Suggestions use the trip as everyone sees it. This continues when your changes have synced."
    public const val CONSENT_PREVIEW_TITLE: String = "Data Being Shared"
    public const val CONSENT_PREVIEW_NOTE: String =
        "Only this is sent. Notes, booking references, costs, links and who is assigned are never included."
    public const val CONSENT_PREVIEW_TRIP: String = "Trip"
    public const val CONSENT_PREVIEW_STOP: String = "Stop"
    public const val CONSENT_PREVIEW_PLAN: String = "Plan"
    public const val CONSENT_PREVIEW_EMPTY: String = "Nothing to share yet."
    public const val CONSENT_SHARED_NOTE: String = "Everyone on the trip can see the suggestions and vote."
    public const val QUESTIONS_HOURS_START: String = "Start"
    public const val QUESTIONS_HOURS_END: String = "End"
    public const val QUESTIONS_NEED_INTEREST: String = "Choose at least one interest."
    public const val QUESTIONS_WALK_NONE: String = "No walking"

    // Consent
    public const val CONSENT_TITLE: String = "Share This Trip With AI?"
    public const val CONSENT_BODY: String =
        "To suggest places, ClearList sends this trip's stop names, dates, places and plan names and times to " +
            "Anthropic, who write the suggestions, and place searches to Apple Maps. Notes, booking references, costs, " +
            "links and who is assigned are never sent."
    public const val CONSENT_RETENTION: String =
        "Suggestions are kept for 30 days unless you accept them. Revoking permission can't recall data already sent."
    public const val VIEW_DATA_SHARED: String = "View Data Being Shared"
    public const val ALLOW_ONCE: String = "Allow Once"
    public const val ALWAYS_ALLOW: String = "Always Allow for This Trip"

    // Questions
    public const val QUESTIONS_INTERESTS: String = "What are you into?"
    public const val QUESTIONS_TRANSPORT: String = "How will you get around?"
    public const val QUESTIONS_PACE: String = "Pace"
    public const val QUESTIONS_BUDGET: String = "Budget"
    public const val QUESTIONS_HOURS: String = "Daily hours"
    public const val QUESTIONS_WALKING: String = "Longest walk"
    public const val QUESTIONS_AVOID: String = "Avoid"
    public const val QUESTIONS_NEEDS: String = "Also"
    public const val NEEDS_CHILDREN: String = "Travelling with children"
    public const val NEEDS_STEP_FREE: String = "Step-free access"
    public const val NEEDS_MEALS: String = "Include meal breaks"
    public const val START_GENERATING: String = "Generate Suggestions"

    // Progress
    public const val CANCEL_GENERATION: String = "Cancel Generation"
    public const val SOMEONE_ELSE_IS_GENERATING: String = "Someone else is generating suggestions"
    public const val REPLACE_UNACCEPTED: String = "Replace Unaccepted Suggestions"
    public const val REPLACE_WOULD_REPLACE: String = "These suggestions will be replaced when the new ones are ready."
    public const val REPLACE_NONE: String = "Nothing to replace."
    public const val PROGRESS_NOTE: String = "You can close this. Suggestions appear on the trip when they're ready."
    public const val TRY_AGAIN_BUTTON: String = "Try Again"
    public const val READY_NOTE: String = "They appear on the trip as AI suggestions. Nothing is added until an admin accepts it."
    public const val STAGES_HEADER: String = "Progress"
    public const val COULDNT_START: String = "Couldn't Suggest an Itinerary"

    // Cards and decisions
    public const val ACCEPT: String = "Accept"
    public const val EDIT: String = "Edit"
    public const val DISCARD: String = "Discard"
    public const val ASK_GROUP_TO_VOTE: String = "Ask Group to Vote"
    public const val CLOSE_VOTING: String = "Close Voting"
    public const val INTERESTED: String = "Interested"
    public const val NOT_FOR_ME: String = "Not for me"
    public const val ACCEPT_DAY: String = "Accept Day"
    public const val DISCARD_REMAINING: String = "Discard Remaining"
    public const val UNDO_DISCARD: String = "Undo Discard"
    public const val ACCEPT_ANYWAY: String = "Accept Anyway"
    public const val CHECKS_NEEDED_TITLE: String = "Some details aren't checked"
    public const val CHECKS_NEEDED_BODY: String =
        "A place or a travel time couldn't be confirmed. You can still accept it and check it yourself."
    public const val CONFLICT_TITLE: String = "Can't accept yet"
    public const val IDEA_LABEL: String = "Idea"

    // Edit sheet
    public const val EDIT_TITLE: String = "Edit Suggestion"
    public const val SAVE: String = "Save"
    public const val FIELD_NAME: String = "Name"
    public const val FIELD_STOP: String = "Stop"
    public const val FIELD_DAY: String = "Day"
    public const val NO_DAY: String = "No Day (Idea)"
    public const val FIELD_TIMED: String = "Set a Time"
    public const val FIELD_STARTS: String = "Starts"
    public const val FIELD_ENDS: String = "Ends"
    public const val FIELD_TRAVEL: String = "Getting There"
    public const val EDIT_NOTE: String = "Changing the day, time, stop or travel mode starts a new round of votes."
    public const val PROBLEM_NAME: String = "Give it a name."
    public const val PROBLEM_ENDS: String = "It must end after it starts."
    public const val PROBLEM_LONG: String = "It can last at most 8 hours."
    public const val PROBLEM_DAY: String = "Choose a day this stop has."

    // Cards and sections
    public const val DISCARDED_LABEL: String = "Discarded"
    public const val AI_SUGGESTIONS: String = "AI Suggestions"
    public const val VOTE: String = "Vote"
    public const val YOUR_VOTE: String = "Your vote"
    public const val COULDNT_DECIDE: String = "Couldn't Update Suggestion"
    public const val OK: String = "OK"

    // Admins and privacy
    public const val OWNER_ADMIN: String = "Owner · Admin"
    public const val ADMIN: String = "Admin"
    public const val MAKE_TRIP_ADMIN: String = "Make Trip Admin"
    public const val REMOVE_ADMIN: String = "Remove Admin"
    public const val STEP_DOWN_AS_ADMIN: String = "Step Down as Admin"
    public const val ADMIN_POWERS: String = "Trip admins can suggest itineraries with AI and accept, edit or discard suggestions."
    public const val VIEWER_BECOMES_EDITOR: String = "They'll also be able to edit plans."
    public const val PLANNING_PRIVACY: String = "AI Planning Privacy"
    public const val PLANNING_PRIVACY_DETAIL: String = "You always allow sharing this trip to suggest itineraries."
    public const val REVOKE_TITLE: String = "Revoke AI Planning Permission?"
    public const val COULDNT_CHANGE_ADMIN: String = "Couldn't Change Admin"
    public const val COULDNT_REVOKE: String = "Couldn't Revoke Permission"
    public const val REMOVE_ADMIN_NOTE: String =
        "They won't be able to suggest itineraries or decide on suggestions any more. They can still edit plans."
    public const val STEP_DOWN_TITLE: String = "Step Down as Admin?"
    public const val STEP_DOWN_NOTE: String =
        "You won't be able to suggest itineraries or decide on suggestions any more. You can still edit plans."
    public const val REVOKE: String = "Revoke"
    public const val REVOKE_NOTE: String = "This stops future sharing for this trip. It can't recall data already sent."

    // Run errors (`run.error`)

    // Refusals (`TripAIError.message`)
    public const val OFFLINE: String = "You're offline. Suggestions need a connection."
    public const val TRY_AGAIN: String = "Something went wrong. Try again."

    // Words by id

    public fun interest(id: String): String =
        when (id) {
            "food" -> "Food"
            "culture" -> "Culture"
            "history" -> "History"
            "nature" -> "Nature"
            "shopping" -> "Shopping"
            "nightlife" -> "Nightlife"
            "relaxation" -> "Relaxation"
            else -> capitalized(id.replace("_", " "))
        }

    public fun avoid(id: String): String =
        when (id) {
            "crowds" -> "Crowds"
            "nightlife" -> "Nightlife"
            "strenuous" -> "Strenuous activities"
            "expensive" -> "Expensive places"
            "long_walks" -> "Long walks"
            else -> capitalized(id.replace("_", " "))
        }

    public fun transport(id: String): String =
        when (id) {
            "walk" -> "Walking"
            "car" -> "Car"
            "taxi" -> "Taxi"
            "transit" -> "Public transport"
            else -> capitalized(id)
        }

    public fun pace(id: String): String =
        when (id) {
            "relaxed" -> "Relaxed"
            "balanced" -> "Balanced"
            "busy" -> "Busy"
            else -> capitalized(id)
        }

    public fun budget(id: String): String =
        when (id) {
            "low" -> "Low"
            "medium" -> "Medium"
            "high" -> "High"
            else -> capitalized(id)
        }

    /** The words of a progress stage; a stage this build doesn't know (or none yet) is "Getting started". */
    public fun stage(id: String?): String =
        when (id) {
            "model" -> "Thinking of ideas"
            "places" -> "Finding places"
            "schedule" -> "Planning your days"
            "publish" -> "Almost done"
            else -> "Getting started"
        }

    public fun someoneIsGenerating(name: String): String = "$name is generating suggestions"

    public fun tallies(
        interested: Int,
        notInterested: Int,
        notVoted: Int,
    ): String = "$interested interested · $notInterested not for me · $notVoted haven't voted"

    public fun accepted(by: String): String = "Accepted by $by"

    public fun discardedName(name: String): String = "Discarded: $name"

    public fun travelMode(id: String): String =
        when (id) {
            "walk" -> "Walk"
            "drive" -> "Drive"
            "transit" -> "Public Transport"
            else -> capitalized(id)
        }

    public fun cardLabel(
        name: String,
        time: String?,
    ): String = "$AI_SUGGESTION, $name, ${time ?: IDEA_LABEL}, $NOT_CONFIRMED"

    public fun travelEstimate(
        minutes: Int,
        mode: String,
        time: String?,
    ): String {
        val word =
            when (mode) {
                "walk" -> "walk"
                "drive" -> "drive"
                "transit" -> "by transit"
                else -> mode
            }
        val base = "About $minutes min $word"
        return if (time != null) "$base, estimated at $time" else base
    }

    public fun conflictReason(reason: String): String =
        when (reason) {
            "overlap" -> "overlaps another plan"
            "travel" -> "doesn't leave enough time to get there"
            "outside_stop" -> "falls outside the stop's days"
            "stop_gone" -> "belongs to a stop that was removed"
            "revision_changed" -> "was changed by someone else"
            "not_suggested" -> "was already decided"
            else -> "can't be accepted"
        }

    public fun madeAdmin(
        actor: String,
        member: String,
    ): String = "$actor ${madeAdminPhrase(member)}"

    public fun removedAdmin(
        actor: String,
        member: String,
    ): String = "$actor ${removedAdminPhrase(member)}"

    /** The activity feed shows the actor's name apart, so it reads the rest. */
    public fun madeAdminPhrase(member: String): String = "made $member a trip admin"

    public fun removedAdminPhrase(member: String): String = "removed $member as a trip admin"

    /** Ownership moved (`owner_changed`, `became_owner`): the actor made `member` the owner / is now the owner. */
    public fun madeOwnerPhrase(member: String): String = "made $member the owner"

    public const val BECAME_OWNER_PHRASE: String = "is now the owner"

    public fun makeAdminTitle(name: String): String = "Make $name a Trip Admin?"

    public fun removeAdminTitle(name: String): String = "Remove $name as Trip Admin?"

    public fun scopeWholeTripTooLong(days: Int): String = "This trip has $days days. Choose up to 7, or pick days."

    public fun walkMinutes(minutes: Int): String = "$minutes min"

    public fun suggestionsReady(count: Int): String = if (count == 1) "1 suggestion is ready" else "$count suggestions are ready"

    /** A whole hour in the reader's short time format, as iOS's `hour(_:locale:)` (`9:00 AM`, `09:00`): the zone never matters. */
    public fun hour(
        hour: Int,
        locale: Locale = Locale.getDefault(),
    ): String =
        java.time.LocalTime
            .of(hour.coerceIn(0, 23), 0)
            .format(
                java.time.format.DateTimeFormatter
                    .ofLocalizedTime(java.time.format.FormatStyle.SHORT)
                    .withLocale(locale),
            )

    /** What a run's `error` says (iOS `runError`). */
    public fun runError(code: String?): String =
        when (code) {
            "provider_unavailable", "provider_timeout" -> "The suggestion service didn't answer. Try again in a moment."
            "provider_refused", "provider_truncated", "invalid_provider_response" -> "The suggestions couldn't be used. Try again."
            "no_candidates" -> "No suggestions fit this trip. Try different interests or days."
            "trip_changed" -> "The trip changed while suggestions were being made. Try again."
            "cancelled" -> "Generation was cancelled."
            "consent_revoked" -> "Permission to share this trip was removed."
            "forbidden" -> "You can no longer suggest itineraries for this trip."
            "interrupted" -> "Generation stopped unexpectedly. Try again."
            "deadline" -> "Generation took too long. Try again."
            "too_many" -> "This trip has too many suggestions; discard some first."
            else -> "Something went wrong. Try again."
        }

    /** What a refusal says (iOS `message(for:)`). */
    public fun message(error: TripAiError): String =
        when (error) {
            TripAiError.Unavailable -> "Itinerary suggestions aren't available yet."
            TripAiError.Forbidden, TripAiError.NotMember -> "You're not on this trip any more."
            TripAiError.AccountUnavailable -> "This account can't use itinerary suggestions right now."
            TripAiError.AdminsOnly -> "Only trip admins can do this."
            TripAiError.OwnerOnly -> MembershipText.OWNER_ONLY
            TripAiError.RevisionChanged -> "Someone changed this suggestion. Check the latest version."
            TripAiError.NotSuggested -> "This suggestion has already been decided."
            TripAiError.PollClosed -> "Voting on this suggestion is closed."
            TripAiError.LocalDraft -> "Only shared trips can vote on suggestions."
            TripAiError.NotRestorable -> "This suggestion can't be restored any more."
            TripAiError.Owner -> "The trip owner is always an admin."
            TripAiError.TooMany -> "This trip has too many suggestions; discard some first."
            TripAiError.ConsentRequired -> "Permission to share this trip has ended. Start again to continue."
            is TripAiError.RunActive -> "Someone else is already generating suggestions for this trip."
            is TripAiError.Conflict ->
                if (error.conflicts.isEmpty()) "These suggestions can't be accepted." else "Some suggestions can't be accepted."
            TripAiError.TripChanged -> "The trip changed. Try again."
            is TripAiError.ScopeInvalid, is TripAiError.TripIncomplete -> "Check the stops and days you chose."
            is TripAiError.ChecksRequired -> "Some details aren't checked yet."
            is TripAiError.RateLimited -> "You've reached the limit for now. Try again later."
            is TripAiError.GenerationUnavailable -> "Itinerary suggestions aren't available right now."
            is TripAiError.BudgetExhausted -> "Itinerary suggestions are busy today. Try again tomorrow."
            TripAiError.Offline -> OFFLINE
            TripAiError.Unauthorized -> "Sign in to use itinerary suggestions."
            TripAiError.InvalidRequest, TripAiError.NotTrip, TripAiError.InvalidBody, TripAiError.BodyTooLarge,
            TripAiError.InvalidSnapshot, TripAiError.SnapshotRequired, TripAiError.SnapshotNotAllowed,
            TripAiError.InvalidPreferences, TripAiError.RunNotFound, TripAiError.Cancelled, is TripAiError.Server,
            TripAiError.MalformedReply, is TripAiError.Unknown,
            -> TRY_AGAIN
        }

    /** Swift's `capitalized`: each word's first letter in upper case, the rest in lower case. */
    private fun capitalized(text: String): String =
        text.split(' ').joinToString(" ") { word -> word.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) } }
}
