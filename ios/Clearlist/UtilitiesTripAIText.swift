//
//  UtilitiesTripAIText.swift
//  Clearlist
//
//  Every user-facing word of the AI trip suggestions (AI trips I1; the sheet, cards, admin rows and errors the
//  next batches use), in one place so Android copies them verbatim into `strings.xml` and pins them in
//  `TripAiSourcesTest`. `nonisolated static let`, so the pure presentation code and the tests read them anywhere.
//  Names and reasons of drafts are never part of a string here: they render verbatim as typed.
//

import Foundation

nonisolated enum TripAIText {
    // MARK: The sparkle and the sheet

    static let generate = "Suggest Itinerary"
    static let sheetTitle = "Suggest Itinerary"
    static let aiSuggestion = "AI suggestion"
    static let notConfirmed = "not confirmed"
    static let openingHoursNotChecked = "Opening hours not checked"
    static let needsChecking = "Needs checking"
    static let cancel = "Cancel"
    static let next = "Next"
    static let done = "Done"

    // Scope
    static let scopeWholeTrip = "Whole Trip"
    static let scopeThisStop = "This Stop"
    static let scopeThisDay = "This Day"
    static let scopeSelectedDays = "Selected Days"
    static let scopeTooManyDays = "Choose up to 7 days."
    static let scopeTooManyStops = "Choose fewer stops. A run can plan up to 10."
    static let scopeNoDays = "There are no days to plan yet. Add dates to the stops first."
    static let scopeNothingChosen = "Choose at least one day."
    static let scopeTitle = "What should we plan?"
    static let scopeDayPrompt = "Day"
    static let scopeDaysHeader = "Days"
    static func scopeWholeTripTooLong(_ days: Int) -> String { "This trip has \(days) days. Choose up to 7, or pick days." }
    static let waitingToSync = "Waiting for your changes to sync"
    static let fixStopsTitle = "Some stops need dates or a place"
    static let fixStopsDetail = "Add dates and a place to these stops so suggestions fit the right days."
    static let fixStop = "Edit Details"
    static let syncingNote = "Suggestions use the trip as everyone sees it. This continues when your changes have synced."
    static let consentPreviewTitle = "Data Being Shared"
    static let consentPreviewNote = "Only this is sent. Notes, booking references, costs, links and who is assigned are never included."
    static let consentPreviewTrip = "Trip"
    static let consentPreviewStop = "Stop"
    static let consentPreviewPlan = "Plan"
    static let consentPreviewEmpty = "Nothing to share yet."
    static let consentSharedNote = "Everyone on the trip can see the suggestions and vote."
    static let questionsHoursStart = "Start"
    static let questionsHoursEnd = "End"
    static let questionsNeedInterest = "Choose at least one interest."
    static let questionsWalkNone = "No walking"
    static func walkMinutes(_ minutes: Int) -> String { "\(minutes) min" }
    static func hour(_ hour: Int, locale: Locale = .current) -> String {
        var parts = DateComponents(); parts.hour = hour; parts.minute = 0
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = TimeZone(identifier: "UTC") ?? .gmt
        guard let date = calendar.date(from: parts) else { return "\(hour):00" }
        return date.formatted(Date.FormatStyle(locale: locale, calendar: calendar, timeZone: calendar.timeZone).hour().minute())
    }

    // Consent
    static let consentTitle = "Share This Trip With AI?"
    static let consentBody = "To suggest places, ClearList sends this trip's stop names, dates, places and plan names and times to Anthropic, who write the suggestions, and place searches to Apple Maps. Notes, booking references, costs, links and who is assigned are never sent."
    static let consentRetention = "Suggestions are kept for 30 days unless you accept them. Revoking permission can't recall data already sent."
    static let viewDataShared = "View Data Being Shared"
    static let allowOnce = "Allow Once"
    static let alwaysAllow = "Always Allow for This Trip"

    // Questions
    static let questionsInterests = "What are you into?"
    static let questionsTransport = "How will you get around?"
    static let questionsPace = "Pace"
    static let questionsBudget = "Budget"
    static let questionsHours = "Daily hours"
    static let questionsWalking = "Longest walk"
    static let questionsAvoid = "Avoid"
    static let questionsNeeds = "Also"
    static let needsChildren = "Travelling with children"
    static let needsStepFree = "Step-free access"
    static let needsMeals = "Include meal breaks"
    static let startGenerating = "Generate Suggestions"

    static func interest(_ id: String) -> String {
        switch id {
        case "food": return "Food"
        case "culture": return "Culture"
        case "history": return "History"
        case "nature": return "Nature"
        case "shopping": return "Shopping"
        case "nightlife": return "Nightlife"
        case "relaxation": return "Relaxation"
        default: return id.replacingOccurrences(of: "_", with: " ").capitalized
        }
    }

    static func avoid(_ id: String) -> String {
        switch id {
        case "crowds": return "Crowds"
        case "nightlife": return "Nightlife"
        case "strenuous": return "Strenuous activities"
        case "expensive": return "Expensive places"
        case "long_walks": return "Long walks"
        default: return id.replacingOccurrences(of: "_", with: " ").capitalized
        }
    }

    static func transport(_ id: String) -> String {
        switch id {
        case "walk": return "Walking"
        case "car": return "Car"
        case "taxi": return "Taxi"
        case "transit": return "Public transport"
        default: return id.capitalized
        }
    }

    static func pace(_ id: String) -> String {
        switch id {
        case "relaxed": return "Relaxed"
        case "balanced": return "Balanced"
        case "busy": return "Busy"
        default: return id.capitalized
        }
    }

    static func budget(_ id: String) -> String {
        switch id {
        case "low": return "Low"
        case "medium": return "Medium"
        case "high": return "High"
        default: return id.capitalized
        }
    }

    // Progress
    static let cancelGeneration = "Cancel Generation"
    static func stage(_ id: String?) -> String {
        switch id {
        case "model": return "Thinking of ideas"
        case "places": return "Finding places"
        case "schedule": return "Planning your days"
        case "publish": return "Almost done"
        default: return "Getting started"
        }
    }
    static func someoneIsGenerating(_ name: String) -> String { "\(name) is generating suggestions" }
    static let someoneElseIsGenerating = "Someone else is generating suggestions"
    static let replaceUnaccepted = "Replace Unaccepted Suggestions"
    static let replaceWouldReplace = "These suggestions will be replaced when the new ones are ready."
    static let replaceNone = "Nothing to replace."
    static let progressNote = "You can close this. Suggestions appear on the trip when they're ready."
    static let tryAgainButton = "Try Again"
    static func suggestionsReady(_ count: Int) -> String {
        count == 1 ? "1 suggestion is ready" : "\(count) suggestions are ready"
    }
    static let readyNote = "They appear on the trip as AI suggestions. Nothing is added until an admin accepts it."
    static let stagesHeader = "Progress"
    static let couldntStart = "Couldn't Suggest an Itinerary"

    // MARK: Cards and decisions

    static let accept = "Accept"
    static let edit = "Edit"
    static let discard = "Discard"
    static let askGroupToVote = "Ask Group to Vote"
    static let closeVoting = "Close Voting"
    static let interested = "Interested"
    static let notForMe = "Not for me"
    static let acceptDay = "Accept Day"
    static let discardRemaining = "Discard Remaining"
    static let undoDiscard = "Undo Discard"
    static let acceptAnyway = "Accept Anyway"
    static let checksNeededTitle = "Some details aren't checked"
    static let checksNeededBody = "A place or a travel time couldn't be confirmed. You can still accept it and check it yourself."
    static let conflictTitle = "Can't accept yet"
    static let ideaLabel = "Idea"

    static func tallies(interested: Int, notInterested: Int, notVoted: Int) -> String {
        "\(interested) interested · \(notInterested) not for me · \(notVoted) haven't voted"
    }

    static func accepted(by name: String) -> String { "Accepted by \(name)" }

    static func cardLabel(name: String, time: String?) -> String {
        "\(aiSuggestion), \(name), \(time ?? ideaLabel), \(notConfirmed)"
    }

    static func travelEstimate(minutes: Int, mode: String, time: String?) -> String {
        let word: String
        switch mode {
        case "walk": word = "walk"
        case "drive": word = "drive"
        case "transit": word = "by transit"
        default: word = mode
        }
        let base = "About \(minutes) min \(word)"
        return time.map { "\(base), estimated at \($0)" } ?? base
    }

    static func conflictReason(_ reason: String) -> String {
        switch reason {
        case "overlap": return "overlaps another plan"
        case "travel": return "doesn't leave enough time to get there"
        case "outside_stop": return "falls outside the stop's days"
        case "stop_gone": return "belongs to a stop that was removed"
        case "revision_changed": return "was changed by someone else"
        case "not_suggested": return "was already decided"
        default: return "can't be accepted"
        }
    }

    // Edit sheet
    static let editTitle = "Edit Suggestion"
    static let save = "Save"
    static let fieldName = "Name"
    static let fieldStop = "Stop"
    static let fieldDay = "Day"
    static let noDay = "No Day (Idea)"
    static let fieldTimed = "Set a Time"
    static let fieldStarts = "Starts"
    static let fieldEnds = "Ends"
    static let fieldTravel = "Getting There"
    static let editNote = "Changing the day, time, stop or travel mode starts a new round of votes."
    static let problemName = "Give it a name."
    static let problemEnds = "It must end after it starts."
    static let problemLong = "It can last at most 8 hours."
    static let problemDay = "Choose a day this stop has."
    static func travelMode(_ id: String) -> String {
        switch id {
        case "walk": return "Walk"
        case "drive": return "Drive"
        case "transit": return "Public Transport"
        default: return id.capitalized
        }
    }

    // Cards and sections
    static let discardedLabel = "Discarded"
    static let aiSuggestions = "AI Suggestions"
    static let vote = "Vote"
    static let yourVote = "Your vote"
    static let couldntDecide = "Couldn't Update Suggestion"
    static let ok = "OK"
    static func discardedName(_ name: String) -> String { "Discarded: \(name)" }

    // MARK: Admins and privacy

    static let ownerAdmin = "Owner · Admin"
    static let admin = "Admin"
    static let makeTripAdmin = "Make Trip Admin"
    static let removeAdmin = "Remove Admin"
    static let stepDownAsAdmin = "Step Down as Admin"
    static let adminPowers = "Trip admins can suggest itineraries with AI and accept, edit or discard suggestions."
    static let viewerBecomesEditor = "They'll also be able to edit plans."
    static let planningPrivacy = "AI Planning Privacy"
    static let planningPrivacyDetail = "You always allow sharing this trip to suggest itineraries."
    static let revokeTitle = "Revoke AI Planning Permission?"
    static let couldntChangeAdmin = "Couldn't Change Admin"
    static let couldntRevoke = "Couldn't Revoke Permission"
    static func makeAdminTitle(_ name: String) -> String { "Make \(name) a Trip Admin?" }
    static func removeAdminTitle(_ name: String) -> String { "Remove \(name) as Trip Admin?" }
    static let removeAdminNote = "They won't be able to suggest itineraries or decide on suggestions any more. They can still edit plans."
    static let stepDownTitle = "Step Down as Admin?"
    static let stepDownNote = "You won't be able to suggest itineraries or decide on suggestions any more. You can still edit plans."
    static let revoke = "Revoke"
    static let revokeNote = "This stops future sharing for this trip. It can't recall data already sent."
    static func madeAdmin(_ actor: String, _ member: String) -> String { "\(actor) \(madeAdminPhrase(member))" }
    static func removedAdmin(_ actor: String, _ member: String) -> String { "\(actor) \(removedAdminPhrase(member))" }
    /// The activity feed shows the actor's name apart, so it reads the rest.
    static func madeAdminPhrase(_ member: String) -> String { "made \(member) a trip admin" }
    static func removedAdminPhrase(_ member: String) -> String { "removed \(member) as a trip admin" }
    /// Ownership moved (`owner_changed`, `became_owner`): the actor made `member` the owner / is now the owner.
    static func madeOwnerPhrase(_ member: String) -> String { "made \(member) the owner" }
    static let becameOwnerPhrase = "is now the owner"

    // MARK: Run errors (`run.error`)

    static func runError(_ code: String?) -> String {
        switch code {
        case "provider_unavailable", "provider_timeout": return "The suggestion service didn't answer. Try again in a moment."
        case "provider_refused", "provider_truncated", "invalid_provider_response":
            return "The suggestions couldn't be used. Try again."
        case "no_candidates": return "No suggestions fit this trip. Try different interests or days."
        case "trip_changed": return "The trip changed while suggestions were being made. Try again."
        case "cancelled": return "Generation was cancelled."
        case "consent_revoked": return "Permission to share this trip was removed."
        case "forbidden": return "You can no longer suggest itineraries for this trip."
        case "interrupted": return "Generation stopped unexpectedly. Try again."
        case "deadline": return "Generation took too long. Try again."
        case "too_many": return "This trip has too many suggestions; discard some first."
        default: return "Something went wrong. Try again."
        }
    }

    // MARK: Refusals (`TripAIError.message`)

    static let offline = "You're offline. Suggestions need a connection."
    static let tryAgain = "Something went wrong. Try again."

    static func message(for error: TripAIError) -> String {
        switch error {
        case .unavailable: return "Itinerary suggestions aren't available yet."
        case .forbidden, .notMember: return "You're not on this trip any more."
        case .accountUnavailable: return "This account can't use itinerary suggestions right now."
        case .adminsOnly: return "Only trip admins can do this."
        case .revisionChanged: return "Someone changed this suggestion. Check the latest version."
        case .notSuggested: return "This suggestion has already been decided."
        case .pollClosed: return "Voting on this suggestion is closed."
        case .localDraft: return "Only shared trips can vote on suggestions."
        case .notRestorable: return "This suggestion can't be restored any more."
        case .owner: return "The trip owner is always an admin."
        case .tooMany: return "This trip has too many suggestions; discard some first."
        case .consentRequired: return "Permission to share this trip has ended. Start again to continue."
        case .runActive: return "Someone else is already generating suggestions for this trip."
        case .conflict(let conflicts):
            return conflicts.isEmpty ? "These suggestions can't be accepted." : "Some suggestions can't be accepted."
        case .tripChanged: return "The trip changed. Try again."
        case .scopeInvalid, .tripIncomplete: return "Check the stops and days you chose."
        case .checksRequired: return "Some details aren't checked yet."
        case .rateLimited: return "You've reached the limit for now. Try again later."
        case .generationUnavailable: return "Itinerary suggestions aren't available right now."
        case .budgetExhausted: return "Itinerary suggestions are busy today. Try again tomorrow."
        case .offline: return offline
        case .unauthorized: return "Sign in to use itinerary suggestions."
        case .invalidRequest, .notTrip, .invalidBody, .bodyTooLarge, .invalidSnapshot, .snapshotRequired,
             .snapshotNotAllowed, .invalidPreferences, .runNotFound, .cancelled, .server, .malformedReply, .unknown:
            return tryAgain
        }
    }
}
