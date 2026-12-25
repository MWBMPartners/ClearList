package com.mwbm.clearlist.core.data.ask

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.AnalyticsStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PurchaseHistoryStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.UserCustomItemStore
import com.mwbm.clearlist.core.data.inbox.ListAboutReader
import com.mwbm.clearlist.core.featureslogic.AmountDefault
import com.mwbm.clearlist.core.featureslogic.AskContext
import com.mwbm.clearlist.core.featureslogic.AskDay
import com.mwbm.clearlist.core.featureslogic.AskMoment
import com.mwbm.clearlist.core.featureslogic.AskProposalText
import com.mwbm.clearlist.core.featureslogic.AskRevision
import com.mwbm.clearlist.core.featureslogic.AskStep
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.AskWord
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.EventRange
import com.mwbm.clearlist.core.featureslogic.ItemRules
import com.mwbm.clearlist.core.featureslogic.ListAdd
import com.mwbm.clearlist.core.featureslogic.ListAssignments
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.ListMember
import com.mwbm.clearlist.core.featureslogic.NativeCommand
import com.mwbm.clearlist.core.featureslogic.ProjectEdits
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.TickOutcome
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.TypedAmount
import com.mwbm.clearlist.core.featureslogic.assigned
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ProjectType
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.network.AskBound
import com.mwbm.clearlist.core.network.AskClient
import com.mwbm.clearlist.core.network.AskProposal
import com.mwbm.clearlist.core.network.AuthClient
import kotlinx.coroutines.flow.first
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Calendar
import java.util.Locale
import java.util.UUID

// Ask ClearList's hands on this device (ClearList V2 P5-1; iOS ServicesAskActions.swift): what `NativeCommand` and
// `AskContext` are told, and the changes a person accepts, each through the app's ordinary commands with their permission
// checks, each with an undo that leaves newer edits alone. Nothing here deletes anything the person didn't just add, shares,
// invites, pays or sends a message, and nothing here talks to a model.

/** What was changed, and how to take it back. */
public class AskChange(
    public val message: AskText,
    /** The list it is on, to open. */
    public val listId: UUID? = null,
    /** Says what it did. Null when there is no undo. */
    public val undo: (suspend () -> AskText)? = null,
    /** A reminder was set: ask for notifications. */
    public val needsNotifications: Boolean = false,
)

public sealed interface AskApplied {
    public class Done(
        public val change: AskChange,
    ) : AskApplied

    /** Nothing was changed, and why. */
    public data class Closed(
        val message: AskText,
    ) : AskApplied
}

/** What this account can see now: every list, trip, stop, group and project that isn't archived or a template. */
public class AskRecords(
    public val lists: List<ClearList>,
    private val itemsByList: Map<UUID, List<ListItem>>,
    public val recipes: List<Recipe>,
    public val recipeLists: Map<UUID, UUID>,
    public val household: List<HouseholdMember>,
) {
    public fun items(list: ClearList): List<ListItem> = itemsByList[list.id].orEmpty()

    public fun list(id: String?): ClearList? = lists.firstOrNull { AskActions.id(it.id) == id }

    public fun list(id: UUID): ClearList? = lists.firstOrNull { it.id == id }

    public fun item(id: String?): Pair<ListItem, ClearList>? {
        for (list in lists) {
            items(list).firstOrNull { AskActions.id(it.id) == id }?.let { return it to list }
        }
        return null
    }
}

public class AskActions(
    internal val store: ListStore,
    internal val repository: ListRepository,
    public val engine: SharedListSyncEngine,
    private val auth: AuthClient,
    private val settings: AppSettings,
    private val rememberedEmoji: RememberedEmoji,
    private val customItems: UserCustomItemStore,
    private val purchases: PurchaseHistoryStore,
    public val clock: Clock,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val locale: () -> Locale = Locale::getDefault,
    /** The account's private lists (A13): Ask takes one only when the person picks it. */
    private val listAbout: () -> ListAboutReader? = { null },
    /** This device's receipts, which [AskReceipts] answers from; null where there are none to read. */
    private val receiptStore: AnalyticsStore? = null,
) {
    /** Every receipt with its lines, newest first. */
    internal suspend fun receipts(): List<Receipt> = receiptStore?.receipts()?.first().orEmpty()

    /** An amount as the person reads it, in the app's currency. */
    internal suspend fun money(): (Double) -> String {
        val code = settings.flow(AppSetting.CURRENCY_CODE).first()
        val locale = locale()
        return { CurrencyFormat.asCurrency(it, code, locale) }
    }

    internal fun today(): LocalDate = now().atZone(zone()).toLocalDate()

    /** 1 Sunday to 7 Saturday. */
    internal fun firstWeekday(): Int = Calendar.getInstance(locale()).firstDayOfWeek

    public suspend fun privateIds(): Set<String> = listAbout()?.leftOutIds().orEmpty()

    public fun locksKnown(): Boolean = listAbout()?.locksKnown() ?: true

    public suspend fun readLocks(client: AskClient) {
        listAbout()?.readLocks(client)
    }

    public val accountScope: String get() = auth.accountScope

    /** This account, lowercased; null when signed out. */
    public val userId: String? get() = auth.currentUserId?.lowercase()

    private fun now(): Instant = clock.instant()

    public fun deviceZone(): ZoneId = zone()

    public fun deviceLocale(): Locale = locale()

    /** The person's currency (Settings). */
    public val currencyCode: String get() = settings[AppSetting.CURRENCY_CODE]

    // Records

    public suspend fun read(): AskRecords {
        val scope = auth.accountScope
        val active = store.activeLists(scope).first().filter { !it.isTemplate && it.isVisible(scope) }
        val everyday = active.filter { it.isEverydayList }
        val stops =
            everyday.filter { it.isItinerary }.flatMap { root ->
                store.observeTree(root.id, scope).first().filter { it.parentListId != null && !it.isTemplate }
            }
        val lists = (everyday + stops).distinctBy { it.id }
        val items = store.visibleItems(scope).first()
        return AskRecords(
            lists,
            lists.associate { list ->
                list.id to
                    ListDetail.uniqueById(items[list.key].orEmpty()).sortedWith(compareBy({ it.sortOrder }, { it.id.toString() }))
            },
            store.recipes(scope).first(),
            store.recipeListIds(scope).first(),
            store.householdMembers().first(),
        )
    }

    public fun canEdit(list: ClearList): Boolean = !list.isSharedViewer

    public fun mayAdd(list: ClearList): Boolean =
        canEdit(list) && (!list.isSharedRemotely || ItemRules.canAdd(engine.itemActor(list), list.rules))

    public fun people(
        list: ClearList,
        records: AskRecords,
    ): List<AssignablePerson> {
        val members =
            if (list.isSharedRemotely) {
                engine.members.value[engine.memberListId(list.id)]
                    .orEmpty()
                    .map { ListMember(it.userId, it.role, it.displayName) }
            } else {
                emptyList()
            }
        return ListAssignments.people(
            list,
            records.items(list),
            members,
            records.household,
            userId,
            engine.myName,
        )
    }

    /** The first and last day of a trip, stop or project's span. */
    private fun days(
        list: ClearList,
        records: AskRecords,
    ): Pair<String?, String?> {
        val days =
            if (list.isStop || !list.isTripNode) {
                TripTree.days(list, records.lists, zone())
            } else {
                TripTree.tripDays(list.id, records.lists, zone())
            }
        return days.firstOrNull() to days.lastOrNull()
    }

    private fun recipeShared(
        recipe: Recipe,
        records: AskRecords,
    ): Boolean = records.recipeLists[recipe.id]?.let { records.list(it)?.isSharedRemotely } == true

    // What the engines are told

    public fun commandInput(
        records: AskRecords,
        text: String,
        defaultListId: UUID?,
    ): NativeCommand.Input {
        val targets =
            records.lists.filter { !it.isStop }.map { list ->
                val kind = kind(list)
                val span =
                    if (kind == NativeCommand.Kind.TRIP || kind == NativeCommand.Kind.PROJECT) days(list, records) else null to null
                NativeCommand.Target(
                    id = id(list.id),
                    name = list.name,
                    kind = kind,
                    listType = list.listType,
                    canEdit = if (kind == NativeCommand.Kind.LIST) mayAdd(list) else canEdit(list),
                    start = span.first,
                    end = span.second,
                )
            } +
                records.recipes.map {
                    NativeCommand.Target(
                        id = id(it.id),
                        name = it.name,
                        kind = NativeCommand.Kind.RECIPE,
                        servings = it.servings?.let(::leadingNumber),
                    )
                }
        return NativeCommand.Input(
            text = text,
            targets = targets,
            items =
                records.lists.flatMap { list ->
                    records.items(list).map { NativeCommand.Item(id(it.id), it.name, id(list.id), it.isChecked) }
                },
            defaultListId = defaultListId?.let(::id),
            now = now(),
            zone = zone(),
            localeTag = locale().toLanguageTag(),
            firstWeekday = Calendar.getInstance(locale()).firstDayOfWeek,
        )
    }

    public fun contextInput(
        records: AskRecords,
        question: String,
        pickedIds: List<String> = emptyList(),
        privateIds: Set<String> = emptySet(),
        locksKnown: Boolean = true,
    ): AskContext.Input {
        val places =
            records.lists.map { list ->
                val kind =
                    when (kind(list)) {
                        NativeCommand.Kind.GROUP -> AskContext.Kind.GROUP
                        NativeCommand.Kind.TRIP -> AskContext.Kind.TRIP
                        NativeCommand.Kind.PROJECT -> AskContext.Kind.PROJECT
                        else -> AskContext.Kind.LIST
                    }
                val span =
                    if (kind == AskContext.Kind.TRIP || kind == AskContext.Kind.PROJECT) days(list, records) else null to null
                val placeZone = if (list.isTripNode) TripTree.zone(list, records.lists, zone()) else zone()
                AskContext.Place(
                    id = id(list.id),
                    kind = kind,
                    name = list.name,
                    revision = revision(list),
                    shared = list.isSharedRemotely,
                    isPrivate = id(list.id) in privateIds,
                    unread = !locksKnown,
                    parentId = list.parentListId?.let(::id),
                    start = span.first,
                    end = span.second,
                    destination = list.eventPlace,
                    items =
                        records.items(list).map { item ->
                            AskContext.Item(
                                id = id(item.id),
                                name = item.name,
                                revision = revision(item),
                                done = item.isChecked,
                                due = item.dueDate?.let { TripTime.localDate(it, zone()) },
                                day = item.dayDate,
                                time = item.startAt?.let { clockText(it, placeZone) },
                                assignee = item.assignedTo,
                                note = item.notes,
                                price = item.estimatedPrice?.let { String.format(Locale.ROOT, "%.2f", it) },
                                bookingRef = item.bookingRef,
                                address = item.place?.address,
                            )
                        },
                    people =
                        if (list.isSharedRemotely) {
                            people(list, records).mapNotNull { person ->
                                person.userId?.let { AskContext.Person(it.lowercase(), person.name) }
                            }
                        } else {
                            emptyList()
                        },
                )
            } +
                records.recipes.map { recipe ->
                    AskContext.Place(
                        id = id(recipe.id),
                        kind = AskContext.Kind.RECIPE,
                        name = recipe.name,
                        revision = revision(recipe),
                        shared = recipeShared(recipe, records),
                        isPrivate = records.recipeLists[recipe.id]?.let { id(it) in privateIds } == true,
                        unread = !locksKnown && records.recipeLists[recipe.id] != null,
                        items = recipe.ingredients.mapIndexed { index, line -> AskContext.Item("${id(recipe.id)}:$index", line) },
                    )
                }
        return AskContext.Input(question = question, places = places, pickedIds = pickedIds)
    }

    // Revisions of what lives on this device

    private fun stamp(date: Instant?): String = date?.epochSecond?.toString().orEmpty()

    private fun revision(list: ClearList): String =
        AskRevision.make(
            listOf(
                list.name,
                list.listType.name,
                list.layout.orEmpty(),
                stamp(list.eventDate),
                stamp(list.eventEndDate),
                list.eventPlace.orEmpty(),
                list.reminderEnabled.toString(),
                stamp(list.reminderDate),
            ),
        )

    private fun revision(item: ListItem): String =
        AskRevision.make(
            listOf(
                item.name,
                item.isChecked.toString(),
                item.quantity.toString(),
                item.unit,
                item.assignedTo.orEmpty(),
                item.assignedToUserId.orEmpty(),
                stamp(item.dueDate),
                item.dayDate.orEmpty(),
                stamp(item.startAt),
                item.notes.orEmpty(),
            ),
        )

    private fun revision(recipe: Recipe): String =
        AskRevision.make(listOf(recipe.name, recipe.ingredients.joinToString("\n"), stamp(recipe.updatedAt)))

    /** The revision [bound]'s record has now, or null when it is gone. */
    public fun revision(
        bound: AskBound,
        records: AskRecords,
    ): String? =
        when (bound.type) {
            "item" -> records.item(bound.id)?.let { revision(it.first) }
            "recipe" -> records.recipes.firstOrNull { id(it.id) == bound.id }?.let(::revision)
            "person" -> "member"
            else -> records.list(bound.id)?.let(::revision)
        }

    // What a proposal names

    public fun subject(
        bound: AskBound,
        records: AskRecords,
    ): AskProposalText.Subject? {
        when (bound.type) {
            "item" -> {
                val (item, list) = records.item(bound.id) ?: return null
                val current =
                    buildMap {
                        put("state", AskText(if (item.isChecked) AskWord.STATE_DONE else AskWord.STATE_NOT_DONE))
                        put("assignee", item.assignedTo?.let(AskText::plain) ?: AskText(AskWord.NOBODY))
                        item.dueDate?.let { put("reminder", AskText.of(AskWord.DUE_AT, AskMoment(it))) }
                    }
                return AskProposalText.Subject(item.name, current, list.name)
            }
            "recipe" -> return records.recipes.firstOrNull { id(it.id) == bound.id }?.let { AskProposalText.Subject(it.name) }
            "person" -> {
                for (list in records.lists.filter { it.isSharedRemotely }) {
                    people(list, records)
                        .firstOrNull { it.userId?.lowercase() == bound.id }
                        ?.let { return AskProposalText.Subject(it.name) }
                }
                return null
            }
            else -> {
                val list = records.list(bound.id) ?: return null
                val span = days(list, records)
                val current =
                    buildMap {
                        put("title", AskText.plain(list.name))
                        list.eventPlace?.let { put("destination", AskText.plain(it)) }
                        span.first?.let { put("start_day", AskText.plain(AskDay(it))) }
                        span.second?.let { put("end_day", AskText.plain(AskDay(it))) }
                        list.reminderDate?.takeIf { list.reminderEnabled }?.let { put("reminder", AskText.plain(AskMoment(it))) }
                    }
                return AskProposalText.Subject(list.name, current)
            }
        }
    }

    // Changes

    /** Items onto a list the person may add to. [typed]: their own words, so "Your Items" learns them. */
    public suspend fun add(
        names: List<NativeCommand.NewItem>,
        list: ClearList,
        typed: Boolean,
    ): AskApplied {
        if (!mayAdd(list)) return closedStep("read_only")
        val added = insert(names, list, typed)
        if (added.isEmpty()) return AskApplied.Closed(AskText(AskWord.NOTHING_ADDED))
        return AskApplied.Done(added(added, list))
    }

    private suspend fun insert(
        names: List<NativeCommand.NewItem>,
        list: ClearList,
        typed: Boolean,
    ): List<ListItem> {
        val remembered = rememberedEmoji.remembered()
        val smart = settings[AppSetting.SMART_SUGGESTIONS]
        val history = names.associate { it.name to purchases.records(it.name) }
        val now = now()
        val added =
            repository.addItems(list) { current, items ->
                val made = mutableListOf<ListItem>()
                for (new in names) {
                    val amount =
                        AmountDefault(
                            ServerBounds.quantity(new.quantity),
                            new.unit,
                        ).takeUnless { new.quantity == 1.0 && new.unit == "each" }
                    ListAdd
                        .newItem(
                            new.name,
                            current,
                            items + made,
                            remembered,
                            history[new.name].orEmpty(),
                            smart,
                            amount = amount,
                            now = now,
                        )?.let(made::add)
                }
                made
            }
        if (typed) added.forEach { customItems.learn(it.name, it.emoji, it.category, list.listType, now) }
        return added
    }

    /** What adding [items] changed: the words and the undo, which takes back only what nobody has touched since. */
    private fun added(
        items: List<ListItem>,
        list: ClearList,
    ): AskChange {
        val kept = items.map { it.id to revision(it) }
        val listId = list.id
        val label: Any = items.singleOrNull()?.name ?: AskText.of(AskWord.ITEMS, items.size)
        return AskChange(AskText.of(AskWord.ADDED, label, list.name), listId, undo = {
            var left = 0
            var found = false
            for ((itemId, revision) in kept) {
                val records = read()
                val now = records.list(listId) ?: break
                found = true
                val item = records.items(now).firstOrNull { it.id == itemId } ?: continue
                val removed =
                    revision(item) == revision &&
                        canEdit(now) &&
                        engine.canRemove(item, now) &&
                        repository.deleteItem(now, itemId)
                if (!removed) left++
            }
            when {
                !found -> AskText(AskWord.LIST_GONE)
                left == 0 -> AskText(AskWord.UNDONE)
                else -> AskText.of(AskWord.PARTLY_UNDONE, left)
            }
        })
    }

    /** Lines as a model wrote them: an amount at the front is read as quick add reads it. */
    private fun newItems(
        lines: List<String>,
        list: ClearList,
    ): List<NativeCommand.NewItem> =
        lines.map { line ->
            val typed = if (TypedAmount.applies(list.listType)) TypedAmount.parse(line) else null
            typed?.let { NativeCommand.NewItem(it.name, it.quantity, it.unit) } ?: NativeCommand.NewItem(line)
        }

    public suspend fun mark(
        itemId: String,
        done: Boolean,
    ): AskApplied {
        val (item, list) = read().item(itemId) ?: return closedStep("not_found")
        if (item.isChecked == done) return closedStep("already")
        if (!canEdit(list)) return closedStep("read_only")
        val actor = engine.itemActor(list)
        val enforced = list.isSharedRemotely
        val waiting = item.isTickPending || item.id in engine.optimisticPendingTickIds.value
        // A waiting tick is only an admin's to act on.
        if (waiting && !actor.isAdmin) return closedStep("read_only")
        val was = repository.rowsOf(item)
        if (!tick(list, item, done, enforced)) return closedStep("refused")
        val after = read().item(itemId)?.first
        if (!waiting && after != null && (after.isTickPending || after.id in engine.optimisticPendingTickIds.value)) {
            return AskApplied.Done(AskChange(AskText.of(AskWord.WAITING_ADMIN, item.name), list.id))
        }
        val word = if (done) AskWord.TICKED else AskWord.UNTICKED
        return AskApplied.Done(
            AskChange(AskText.of(word, item.name), list.id, undo = {
                val now = read().item(itemId)
                when {
                    now == null || now.first.isChecked != done -> AskText(AskWord.CHANGED_SINCE)
                    !canEdit(now.second) -> AskText(AskWord.VIEW_ONLY_NOW)
                    !tick(now.second, now.first, !done, now.second.isSharedRemotely, was) -> AskStep.undone("refused", 0)
                    else -> AskText(AskWord.UNDONE)
                }
            }),
        )
    }

    /** Ticks or unticks as the list's rules allow, as the row does. */
    private suspend fun tick(
        list: ClearList,
        item: ListItem,
        done: Boolean,
        enforced: Boolean,
        /** Undoing: the item's rows as they were before the tick ([ListRepository.rowsOf]). */
        undoing: List<Pair<ListKey, ListItem>>? = null,
    ): Boolean {
        if (enforced) {
            val actor = engine.itemActor(list)
            val allowed =
                if (done) {
                    ItemRules.tick(item, actor, list.rules) != TickOutcome.REFUSED
                } else {
                    ItemRules.canUntick(item, actor, list.rules)
                }
            if (!allowed) return false
        }
        return if (undoing == null) {
            repository.setChecked(list, item.id, done) != null
        } else {
            repository.undoTick(list, item.id, undoing, !done) != null
        }
    }

    /** A reminder is the item's due date, which this app reminds at; 6 pm when no time was said. */
    public suspend fun remind(
        itemId: String,
        day: String,
        time: String?,
    ): AskApplied {
        val (item, list) = read().item(itemId) ?: return closedStep("not_found")
        if (!canEdit(list)) return closedStep("read_only")
        val date = date(day, time)?.takeIf { it > now() } ?: return AskApplied.Closed(AskText(AskWord.TIME_PASSED))
        val old = item.dueDate
        repository.editItem(list, item.id) { it.copy(dueDate = date) } ?: return closedStep("refused")
        return AskApplied.Done(
            AskChange(
                AskText.of(AskWord.REMINDER_SET, item.name, AskMoment(date)),
                list.id,
                undo = {
                    val now = read().item(itemId)
                    when {
                        now == null || now.first.dueDate != date -> AskText(AskWord.CHANGED_SINCE)
                        !canEdit(now.second) -> AskText(AskWord.VIEW_ONLY_NOW)
                        else -> {
                            repository.editItem(now.second, now.first.id) { it.copy(dueDate = old) }
                            AskText(AskWord.UNDONE)
                        }
                    }
                },
                needsNotifications = true,
            ),
        )
    }

    private fun date(
        day: String,
        time: String?,
    ): Instant? {
        val parts = (time ?: "18:00").split(':').mapNotNull { it.toIntOrNull() }
        if (parts.size != 2) return null
        return TripTime.instant(day, parts[0] * 60 + parts[1], zone())
    }

    /** A list's one-off reminder. A repeating list keeps its schedule. */
    private suspend fun remindList(
        list: ClearList,
        day: String,
        time: String?,
    ): AskApplied {
        if (!canEdit(list)) return closedStep("read_only")
        val open = read().items(list).count { !it.isChecked && !it.isCrossedOut }
        if (kind(list) != NativeCommand.Kind.LIST || list.recurrence != RecurrenceFrequency.OFF || open == 0) {
            return AskApplied.Closed(AskText(AskWord.SET_ON_LIST))
        }
        val date = date(day, time)?.takeIf { it > now() } ?: return AskApplied.Closed(AskText(AskWord.TIME_PASSED))
        val at = date.atZone(zone())
        repository.editList(list) {
            it.copy(reminderEnabled = true, reminderDate = date, reminderHour = at.hour, reminderMinute = at.minute)
        } ?: return closedStep("refused")
        val listId = list.id
        return AskApplied.Done(
            AskChange(
                AskText.of(AskWord.REMINDER_SET, list.name, AskMoment(date)),
                listId,
                undo = {
                    editIfUnchanged(listId, { it.reminderDate == date }) {
                        it.copy(
                            reminderEnabled = list.reminderEnabled,
                            reminderDate = list.reminderDate,
                            reminderHour = list.reminderHour,
                            reminderMinute = list.reminderMinute,
                        )
                    }
                },
                needsNotifications = true,
            ),
        )
    }

    /** An undo of one list's field: only while it is still as this left it, and still the person's to change. */
    private suspend fun editIfUnchanged(
        listId: UUID,
        unchanged: (ClearList) -> Boolean,
        restore: (ClearList) -> ClearList,
    ): AskText {
        val list = read().list(listId)
        return when {
            list == null || !unchanged(list) -> AskText(AskWord.CHANGED_SINCE)
            !canEdit(list) -> AskText(AskWord.VIEW_ONLY_NOW)
            else -> {
                repository.editList(list, restore)
                AskText(AskWord.UNDONE)
            }
        }
    }

    private suspend fun createList(
        title: String,
        lines: List<String>,
    ): AskApplied {
        val list =
            repository.createList(
                ClearList(name = ServerBounds.text(title, ServerBounds.NAME_LENGTH), createdAt = now(), updatedAt = now()),
            )
        insert(newItems(lines, list), list, typed = false)
        val records = read()
        val made = records.list(list.id) ?: list
        val madeRevision = revision(made)
        val madeItems = records.items(made).associate { it.id to revision(it) }
        return AskApplied.Done(
            AskChange(AskText.of(AskWord.CREATED, made.name), list.id, undo = {
                val later = read()
                val now = later.list(list.id)
                when {
                    now == null -> AskStep.undone("not_found", 0)
                    !canEdit(now) -> AskText(AskWord.VIEW_ONLY_NOW)
                    revision(now) != madeRevision ||
                        now.isSharedRemotely ||
                        later.items(now).associate { it.id to revision(it) } != madeItems -> AskText(AskWord.CHANGED_SINCE)
                    else -> {
                        repository.deleteList(now)
                        AskText(AskWord.UNDONE)
                    }
                }
            }),
        )
    }

    /** A project's own fields a person can change, beyond a list's. */
    private fun projectStamp(project: ClearList): String =
        AskRevision.make(
            listOf(
                revision(project),
                project.emoji,
                project.projectType.orEmpty(),
                (project.projectBudgetMinor ?: -1).toString(),
                project.projectBudgetCurrency.orEmpty(),
                project.parentListId?.toString().orEmpty(),
                project.groupId?.toString().orEmpty(),
                project.projectLinks.size.toString(),
            ),
        )

    /** A general project, made as the New Project sheet makes one. A project has no note. */
    private suspend fun createProject(title: String): AskApplied {
        val name = ServerBounds.text(title, ServerBounds.NAME_LENGTH)
        if (name.isBlank()) return AskApplied.Closed(AskText(AskWord.NEEDS_NAME))
        val project =
            repository.createList(ProjectEdits.create(name, ProjectType.GENERAL, null, null, auth.accountScope, now()))
        val made = projectStamp(read().list(project.id) ?: project)
        return AskApplied.Done(
            AskChange(AskText.of(AskWord.CREATED_PROJECT, project.name), project.id, undo = {
                val records = read()
                val now = records.list(project.id)
                when {
                    now == null -> AskStep.undone("not_found", 0)
                    !canEdit(now) -> AskText(AskWord.VIEW_ONLY_NOW)
                    // Only one nobody has touched: no tasks, no links, nothing filed in it, not shared.
                    projectStamp(now) != made ||
                        now.isSharedRemotely ||
                        records.items(now).isNotEmpty() ||
                        records.lists.any { it.parentListId == now.id } -> AskText(AskWord.CHANGED_SINCE)
                    else -> {
                        repository.deleteList(now)
                        AskText(AskWord.UNDONE)
                    }
                }
            }),
        )
    }

    private suspend fun changeTrip(
        trip: ClearList,
        field: String,
        value: String,
    ): AskApplied {
        if (!trip.isTripNode || trip.isStop) return closedStep("not_found")
        if (!canEdit(trip)) return closedStep("read_only")
        val id = trip.id

        suspend fun change(
            message: AskWord,
            name: String,
            edit: (ClearList) -> ClearList,
            unchanged: (ClearList) -> Boolean,
            restore: (ClearList) -> ClearList,
        ): AskApplied {
            repository.editList(trip, edit) ?: return closedStep("refused")
            return AskApplied.Done(
                AskChange(AskText.of(message, name), id, undo = { editIfUnchanged(id, unchanged, restore) }),
            )
        }
        return when (field) {
            "title" -> {
                val new = ServerBounds.text(value, ServerBounds.NAME_LENGTH)
                change(AskWord.RENAMED, new, { it.copy(name = new) }, { it.name == new }, { it.copy(name = trip.name) })
            }
            "destination" -> {
                val new = ServerBounds.text(value, ServerBounds.DISPLAY_NAME_LENGTH)
                // The old map place no longer matches the words.
                change(
                    AskWord.CHANGED_PLACE,
                    trip.name,
                    { it.copy(eventPlace = new, place = null) },
                    { it.eventPlace == new },
                    { it.copy(eventPlace = trip.eventPlace, place = trip.place) },
                )
            }
            "start_day", "end_day" -> {
                val records = read()
                if (TripTree.children(trip.id, records.lists).isNotEmpty()) return closedStep("needs_app")
                val span = days(trip, records)
                val first = if (field == "start_day") value else span.first ?: value
                val last = if (field == "end_day") value else span.second ?: value
                val tripZone = TripTree.zone(trip, records.lists, zone())
                val start = TripTime.noon(first, tripZone)
                val end = TripTime.noon(last, tripZone)
                if (last < first || start == null || end == null || end.epochSecond - start.epochSecond > YEAR_SECONDS) {
                    return closedStep("dates")
                }
                val kept = TripTime.days(start, end, tripZone).toSet()
                if (records.items(trip).any { item -> item.dayDate?.let { it !in kept } == true }) return closedStep("needs_app")
                val until = end.takeIf { last > first }
                change(
                    AskWord.CHANGED_DATES,
                    trip.name,
                    { it.copy(eventDate = start, eventEndDate = until) },
                    { it.eventDate == start && EventRange.effectiveEnd(it) == until },
                    { it.copy(eventDate = trip.eventDate, eventEndDate = trip.eventEndDate) },
                )
            }
            else -> AskApplied.Closed(AskText(AskWord.CANT_CHANGE))
        }
    }

    private suspend fun assign(
        itemId: String,
        userId: String,
    ): AskApplied {
        val records = read()
        val (item, list) = records.item(itemId) ?: return closedStep("not_found")
        val people = people(list, records)
        val person = people.firstOrNull { it.userId?.lowercase() == userId } ?: return closedStep("not_found")
        if (!canEdit(list)) return closedStep("read_only")
        val old = people.firstOrNull { it.id == item.assigneeKey }
        val key = item.assigned(person).assigneeKey
        repository.assign(list, item.id, person) ?: return closedStep("refused")
        return AskApplied.Done(
            AskChange(AskText.of(AskWord.GAVE, item.name, person.name), list.id, undo = {
                val now = read().item(itemId)
                when {
                    now == null || now.first.assigneeKey != key -> AskText(AskWord.CHANGED_SINCE)
                    !canEdit(now.second) -> AskText(AskWord.VIEW_ONLY_NOW)
                    else -> {
                        repository.assign(now.second, now.first.id, old)
                        AskText(AskWord.UNDONE)
                    }
                }
            }),
        )
    }

    /** An approved proposal the server left to the app (§17.4 `device`). The caller has checked the key and the revision. */
    public suspend fun apply(proposal: AskProposal): AskApplied {
        val records = read()
        val target = proposal.target
        val gone = closedStep("not_found")
        return when (proposal.action) {
            "item.add" -> {
                val list = records.list(target?.id) ?: return gone
                add(newItems(proposal.lines("items"), list), list, typed = false)
            }
            "item.mark" -> mark(target?.id ?: return gone, proposal.text("state") == "done")
            "reminder.propose" -> {
                val day = proposal.text("day")
                if (target == null || day == null) {
                    gone
                } else if (target.type == "item") {
                    remind(target.id, day, proposal.text("time"))
                } else {
                    records.list(target.id)?.let { remindList(it, day, proposal.text("time")) } ?: gone
                }
            }
            "list.create" -> createList(proposal.text("title").orEmpty(), proposal.lines("items"))
            "project.create" -> createProject(proposal.text("title").orEmpty())
            "trip.change" -> {
                val trip = records.list(target?.id)
                val field = proposal.text("field")
                val value = proposal.text("value")
                if (trip == null || field == null || value == null) gone else changeTrip(trip, field, value)
            }
            "assignment.propose" -> {
                val person = proposal.ref("assignee")
                if (target == null || person == null) gone else assign(target.id, person.id)
            }
            else -> AskApplied.Closed(AskText(AskWord.CANT_DO))
        }
    }

    private fun closedStep(state: String): AskApplied = AskApplied.Closed((AskStep.from(state) as AskStep.Closed).message)

    public companion object {
        private const val YEAR_SECONDS = 366L * 86_400

        public fun id(uuid: UUID): String = uuid.toString().lowercase()

        public fun kind(list: ClearList): NativeCommand.Kind =
            when {
                list.isGroup -> NativeCommand.Kind.GROUP
                list.isTripNode -> NativeCommand.Kind.TRIP
                list.isProject -> NativeCommand.Kind.PROJECT
                else -> NativeCommand.Kind.LIST
            }

        private fun leadingNumber(text: String): Int? = text.dropWhile { !it.isDigit() }.takeWhile { it.isDigit() }.toIntOrNull()

        private fun clockText(
            instant: Instant,
            zone: ZoneId,
        ): String {
            val time = instant.atZone(zone).toLocalTime()
            return String.format(Locale.ROOT, "%02d:%02d", time.hour, time.minute)
        }
    }
}
