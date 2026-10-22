//
//  AIQuestionsWidget.swift
//  ClearlistWidget
//
//  "AI questions": what the person's own AI agent needs from them (its
//  questions pause a list until answered) and when it last checked their AI
//  lists. Reads the snapshot the app writes (`WidgetAISnapshot`).
//

import WidgetKit
import SwiftUI

struct AIQuestionsEntry: TimelineEntry {
    let date: Date
    let snapshot: WidgetAISnapshot?
}

struct AIQuestionsProvider: TimelineProvider {
    func placeholder(in context: Context) -> AIQuestionsEntry {
        AIQuestionsEntry(date: .now, snapshot: .sample)
    }

    func getSnapshot(in context: Context, completion: @escaping (AIQuestionsEntry) -> Void) {
        completion(AIQuestionsEntry(date: .now, snapshot: context.isPreview ? .sample : AppGroupService.readAIWidgetData()))
    }

    /// The app reloads this whenever its AI state changes; the half-hourly
    /// refresh keeps "checked … ago" honest in between.
    func getTimeline(in context: Context, completion: @escaping (Timeline<AIQuestionsEntry>) -> Void) {
        let entry = AIQuestionsEntry(date: .now, snapshot: AppGroupService.readAIWidgetData())
        completion(Timeline(entries: [entry], policy: .after(Date(timeIntervalSinceNow: 30 * 60))))
    }
}

struct AIQuestionsWidget: Widget {
    let kind = "ClearlistAIQuestions"

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: AIQuestionsProvider()) { entry in
            AIQuestionsWidgetView(entry: entry)
                .containerBackground(.fill.tertiary, for: .widget)
        }
        .configurationDisplayName("AI questions")
        .description("What your AI needs from you, and when it last checked your lists.")
        .supportedFamilies(Self.families)
    }

    /// Home Screen sizes, plus the Lock Screen on iPhone.
    private static var families: [WidgetFamily] {
        #if os(iOS)
        [.systemSmall, .systemMedium, .systemLarge, .accessoryRectangular, .accessoryCircular]
        #else
        [.systemSmall, .systemMedium, .systemLarge]
        #endif
    }
}

// MARK: - Views

struct AIQuestionsWidgetView: View {
    let entry: AIQuestionsEntry
    @Environment(\.widgetFamily) private var family

    private var snapshot: WidgetAISnapshot { entry.snapshot ?? .empty }

    var body: some View {
        if snapshot.lists.isEmpty {
            noAILists
        } else {
            switch family {
            #if os(iOS)
            case .accessoryCircular: circular
            case .accessoryRectangular: rectangular
            #endif
            case .systemMedium: rows(slots: 2)
            case .systemLarge: rows(slots: 6)
            default: small
            }
        }
    }

    // ── Sizes ──────────────────────────────────────────────────────────────

    private var small: some View {
        let questions = snapshot.questions
        return VStack(alignment: .leading, spacing: 6) {
            HStack {
                WidgetRobot().foregroundStyle(questions.isEmpty ? Color.accentColor : Color.orange).frame(width: 24, height: 24)
                Spacer()
            }
            Spacer(minLength: 0)
            if let first = questions.first {
                Text("\(questions.count)")
                    .font(.system(size: 34, weight: .bold, design: .rounded))
                Text(questions.count == 1 ? "question waiting" : "questions waiting")
                    .font(.system(size: 12, weight: .semibold))
                Text(first.itemName)
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            } else {
                Text("All clear")
                    .font(.system(size: 20, weight: .bold, design: .rounded))
                lastCheckLine(font: .system(size: 12))
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .widgetURL(questions.first.map { listURL($0.listID) } ?? listURL(snapshot.lists.first?.listID))
        .accessibilityElement(children: .combine)
    }

    /// Questions first (they pause a list), then each AI list's status in the rows left.
    private func rows(slots: Int) -> some View {
        let questions = Array(snapshot.questions.prefix(family == .systemLarge ? 3 : slots))
        let lists = Array(snapshot.lists.prefix(max(0, slots - questions.count)))
        return VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                WidgetRobot().foregroundStyle(snapshot.questions.isEmpty ? Color.accentColor : Color.orange).frame(width: 20, height: 20)
                Text(snapshot.questions.isEmpty ? "Your AI" : "Your AI has \(snapshot.questions.count) question\(snapshot.questions.count == 1 ? "" : "s")")
                    .font(.system(size: 14, weight: .semibold))
                Spacer()
                if snapshot.doneToday > 0 {
                    Text("\(snapshot.doneToday) done today")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.secondary)
                }
            }
            ForEach(questions, id: \.itemID) { question in
                Link(destination: listURL(question.listID)) {
                    HStack(alignment: .top, spacing: 8) {
                        Circle().fill(Color(hex: question.accentColorHex)).frame(width: 8, height: 8).padding(.top, 5)
                        VStack(alignment: .leading, spacing: 1) {
                            Text(question.itemName).font(.system(size: 13, weight: .semibold)).lineLimit(1)
                            Text(question.question).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(2)
                        }
                    }
                }
            }
            ForEach(lists, id: \.listID) { status in
                Link(destination: listURL(status.listID)) { listRow(status) }
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func listRow(_ status: WidgetAISnapshot.ListStatus) -> some View {
        HStack(spacing: 8) {
            Circle().fill(Color(hex: status.accentColorHex)).frame(width: 8, height: 8)
            VStack(alignment: .leading, spacing: 1) {
                Text(status.listName).font(.system(size: 13, weight: .semibold)).lineLimit(1)
                Group {
                    if status.paused {
                        Text("Paused")
                    } else if let working = status.working {
                        Text("Working on \(working)")
                    } else if let checked = status.lastCheckedAt {
                        Text("\(status.agent ?? "Your AI") checked \(checked, style: .relative) ago")
                    } else {
                        Text("Not checked yet")
                    }
                }
                .font(.system(size: 12))
                .foregroundStyle(.secondary)
                .lineLimit(1)
            }
            Spacer(minLength: 4)
            if status.queued > 0 {
                Text("\(status.queued) waiting")
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.secondary)
            }
        }
    }

    #if os(iOS)
    private var rectangular: some View {
        VStack(alignment: .leading, spacing: 1) {
            HStack(spacing: 4) {
                WidgetRobot().frame(width: 14, height: 14).widgetAccentable()
                Text(snapshot.questions.isEmpty ? "All clear"
                     : "\(snapshot.questions.count) question\(snapshot.questions.count == 1 ? "" : "s")")
                    .font(.headline)
            }
            if let first = snapshot.questions.first {
                Text(first.itemName).font(.caption).lineLimit(1)
                Text(first.question).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
            } else {
                lastCheckLine(font: .caption)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .widgetURL(snapshot.questions.first.map { listURL($0.listID) } ?? listURL(snapshot.lists.first?.listID))
    }

    private var circular: some View {
        ZStack {
            AccessoryWidgetBackground()
            VStack(spacing: 0) {
                WidgetRobot().frame(width: 16, height: 16).widgetAccentable()
                Text("\(snapshot.questions.count)").font(.system(size: 16, weight: .bold, design: .rounded))
            }
        }
        .accessibilityLabel("\(snapshot.questions.count) AI questions waiting")
        .widgetURL(snapshot.questions.first.map { listURL($0.listID) } ?? listURL(snapshot.lists.first?.listID))
    }
    #endif

    private var noAILists: some View {
        VStack(spacing: 6) {
            WidgetRobot().foregroundStyle(.secondary).frame(width: 22, height: 22)
            if !Self.isAccessory(family) || Self.isRectangular(family) {
                Text(Self.isRectangular(family) ? "No AI lists" : "Turn on AI for a list in Clearlist")
                    .font(.system(size: 12, weight: .medium))
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.secondary)
            }
        }
        .widgetURL(URL(string: "clearlist://"))
    }

    private static func isAccessory(_ family: WidgetFamily) -> Bool {
        #if os(iOS)
        family == .accessoryCircular || family == .accessoryRectangular
        #else
        false
        #endif
    }

    private static func isRectangular(_ family: WidgetFamily) -> Bool {
        #if os(iOS)
        family == .accessoryRectangular
        #else
        false
        #endif
    }

    /// "Claude checked 12 min ago", from the most recent check of any list.
    @ViewBuilder private func lastCheckLine(font: Font) -> some View {
        if let latest = snapshot.lists.compactMap({ s in s.lastCheckedAt.map { (s.agent ?? "Your AI", $0) } }).max(by: { $0.1 < $1.1 }) {
            Text("\(latest.0) checked \(latest.1, style: .relative) ago").font(font).foregroundStyle(.secondary).lineLimit(2)
        } else {
            Text("Your AI hasn't checked yet").font(font).foregroundStyle(.secondary).lineLimit(2)
        }
    }
}

private func listURL(_ id: String?) -> URL {
    id.flatMap { URL(string: "clearlist://list?id=\($0)") } ?? URL(string: "clearlist://")!
}

/// The app's robot (RobotIcon), drawn here too: the widget can't use app views.
struct WidgetRobot: View {
    var body: some View {
        GeometryReader { proxy in
            let size = min(proxy.size.width, proxy.size.height)
            ZStack {
                Outline().stroke(style: StrokeStyle(lineWidth: max(1, size * 0.085), lineCap: .round, lineJoin: .round))
                Features().fill()
            }
            .frame(width: size, height: size)
        }
        .aspectRatio(1, contentMode: .fit)
        .accessibilityHidden(true)
    }

    private struct Outline: Shape {
        func path(in r: CGRect) -> Path {
            let w = r.width, h = r.height
            func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: r.minX + x * w, y: r.minY + y * h) }
            var path = Path()
            path.addRoundedRect(in: CGRect(origin: p(0.17, 0.27), size: CGSize(width: 0.66 * w, height: 0.58 * h)),
                                cornerSize: CGSize(width: 0.17 * w, height: 0.17 * h), style: .continuous)
            path.move(to: p(0.5, 0.27)); path.addLine(to: p(0.5, 0.13))
            path.move(to: p(0.17, 0.5)); path.addLine(to: p(0.06, 0.5)); path.addLine(to: p(0.06, 0.64))
            path.move(to: p(0.83, 0.5)); path.addLine(to: p(0.94, 0.5)); path.addLine(to: p(0.94, 0.64))
            path.move(to: p(0.39, 0.7)); path.addLine(to: p(0.61, 0.7))
            return path
        }
    }

    private struct Features: Shape {
        func path(in r: CGRect) -> Path {
            let w = r.width, h = r.height
            func dot(_ x: CGFloat, _ y: CGFloat, _ radius: CGFloat) -> CGRect {
                CGRect(x: r.minX + (x - radius) * w, y: r.minY + (y - radius) * h, width: 2 * radius * w, height: 2 * radius * h)
            }
            var path = Path()
            path.addEllipse(in: dot(0.5, 0.09, 0.065))
            path.addEllipse(in: dot(0.38, 0.5, 0.07))
            path.addEllipse(in: dot(0.62, 0.5, 0.07))
            return path
        }
    }
}

extension WidgetAISnapshot {
    static let sample = WidgetAISnapshot(
        questions: [
            .init(listID: "", listName: "Wedding", accentColorHex: "#AF52DE", itemID: "1", itemName: "Book the venue",
                  question: "Saturday 14th or Sunday 15th? Both are free at The Old Barn."),
        ],
        lists: [
            .init(listID: "", listName: "Wedding", accentColorHex: "#AF52DE", queued: 3, working: "Compare photographers",
                  paused: false, agent: "Claude", lastCheckedAt: Date(timeIntervalSinceNow: -12 * 60)),
            .init(listID: "", listName: "Errands", accentColorHex: "#007AFF", queued: 0, working: nil,
                  paused: false, agent: "Claude", lastCheckedAt: Date(timeIntervalSinceNow: -40 * 60)),
        ],
        doneToday: 2)
}

#Preview("Small", as: .systemSmall) { AIQuestionsWidget() } timeline: { AIQuestionsEntry(date: .now, snapshot: .sample) }
#Preview("Medium", as: .systemMedium) { AIQuestionsWidget() } timeline: { AIQuestionsEntry(date: .now, snapshot: .sample) }
#Preview("Large", as: .systemLarge) { AIQuestionsWidget() } timeline: { AIQuestionsEntry(date: .now, snapshot: .sample) }
