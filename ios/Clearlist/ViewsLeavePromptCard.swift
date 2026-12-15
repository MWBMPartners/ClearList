//
//  ViewsLeavePromptCard.swift
//  Clearlist
//
//  The card on today's Day page that asks for notification permission (holiday plan M9a §2.6): "Know when to leave".
//  Never shown unprompted anywhere else. The rule is the pure `LeavePrompt.shows`; the card adds the system's answer
//  (not asked yet) and the person's "Not Now". Debug: `-clearlist.uiTestLeavePrompt show` makes it "not asked yet" and
//  puts the clock at 08:00 London today, so the seeded day always has a plan still to come.
//
//  Identifiers: leave-prompt, leave-prompt-on, leave-prompt-dismiss.
//

import SwiftUI

struct LeavePromptCard: View {
    /// The system's answer, loaded by the Day page (it decides whether the row exists at all).
    @Binding var status: LeaveAuthorization?

    @AppStorage(LeaveReminders.dismissedKey) private var dismissed = false
    @State private var asking = false

    var body: some View { card }

    private var card: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .top, spacing: 10) {
                Image(systemName: "bell.badge")
                    .font(.app(.title3))
                    .foregroundStyle(Theme.current.accent)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Know when to leave").appFont(size: 17, weight: .semibold)
                    Text("Get a reminder 10 minutes before you need to set off for your next plan.")
                        .appFont(size: 15)
                        .foregroundStyle(.secondary)
                }
            }
            .accessibilityElement(children: .combine)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) { buttons }
                VStack(alignment: .leading, spacing: 4) { buttons }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(Theme.current.accent.opacity(0.12), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("leave-prompt")
    }

    @ViewBuilder
    private var buttons: some View {
        Button {
            Task { await turnOn() }
        } label: {
            Text("Turn On").appFont(size: 15, weight: .semibold).frame(minWidth: 44, minHeight: 44)
        }
        .buttonStyle(.borderedProminent)
        // The style's filled accent and its ink: white on a dark-mode accent was 1.1–2.9:1.
        .tint(Theme.current.accentFill)
        .foregroundStyle(Theme.current.onAccentFill)
        .disabled(asking)
        .accessibilityIdentifier("leave-prompt-on")
        Button {
            dismissed = true
        } label: {
            Text("Not Now").appFont(size: 15).frame(minWidth: 44, minHeight: 44)
        }
        .buttonStyle(.bordered)
        .accessibilityIdentifier("leave-prompt-dismiss")
    }

    private func turnOn() async {
        asking = true
        await NotificationService.shared.requestAuthorizationIfNeeded()
        status = await SystemLeaveNotificationCenter().authorization()
        asking = false
        NotificationCenter.default.post(name: .nowNextRefreshRequested, object: nil)
    }

    // MARK: The rule's inputs

    /// Not asked yet: the system's answer, or forced in the debug build's UI tests.
    static func notAskedYet(_ status: LeaveAuthorization?) -> Bool {
        #if DEBUG
        if forced { return true }
        #endif
        return status == .notDetermined
    }

    /// The moment the card judges "a plan still to come" by: now, or a fixed one in the debug build's UI tests.
    static var now: Date {
        #if DEBUG
        if forced, let london = TimeZone(identifier: "Europe/London") {
            return TripTime.instant(day: TripTime.localDate(Date(), zone: london), minute: 480, zone: london) ?? Date()
        }
        #endif
        return Date()
    }

    /// A timed plan that hasn't started, isn't done and isn't crossed out.
    static func hasUpcomingTimedPlan(_ plans: [ListItem], now: Date) -> Bool {
        plans.contains { item in
            guard let start = item.startAt else { return false }
            return start > now && !item.isChecked && !item.isCrossedOut
        }
    }

    #if DEBUG
    static var forced: Bool { UserDefaults.standard.string(forKey: "clearlist.uiTestLeavePrompt") == "show" }
    #endif
}
