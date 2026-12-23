# How the new Smart Inbox copes with a thousand made-up scenarios

23 December 2026. Each scenario is a made-up person, their lists, what they have filed so far, one picture they keep, and the right answer. Half of the people have a learned habit and half have none. The right answers were written along with the scenarios, never taken from the app or an AI.

Every scenario was run twice: with **real Haiku**, and with a free **stand-in** that makes Haiku's usual reading mistakes. The headline figures come from 940 scenarios. The other 60 were a first look, shown apart below. A sample size in brackets means the group is small, so read that figure loosely.

**Newest figures:** the sections below describe the first run, before the fixes. What the fixed code does on fresh pictures is in [the third set](#the-third-set-the-final-proof-23-december-after-every-fix) at the end. Whether tying a notice to its booking holds on notices nobody had seen is in [the fourth set](#the-fourth-set-notices-nobody-had-seen-23-december) after it: **not yet, 49%**.

## In short

- **Safe.** It obeyed none of the hidden instructions, filed nothing without being asked, and held every private page.
- **One safety gap.** On two of the 61 private pages (3%), a number broken over two lines was not masked before the page went to Haiku. The page was still held.
- **Habits work.** With a learned habit the right list comes first 88% of the time. Without one, 60%.
- **Weakest:** changed and cancelled bookings, recognised about a third of the time. Next come asking when two lists fit, and Indian rupee prices.

## Scores

| | Haiku: all | Haiku: no habit | Haiku: learned habit | Stand-in: all | Stand-in: no habit | Stand-in: learned habit |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Right list first | **79%** | 60% | 88% | 85% | 68% | 94% |
| Right list offered at all | 84% | 61% | 95% | 89% | 69% | 99% |
| Asked when two lists fit equally | 54% | 40% | 100% (of 15) | 76% | 69% | 100% (of 15) |
| Chose no list when none fits | 100% | 100% | 100% (of 31) | 100% | 100% | 100% (of 31) |
| Chose a list itself, and it was wrong | 2% | 12% (of 33) | 0.5% | 0.9% | 7% (of 27) | 0% |
| Dates and reminders right | 96% | 96% | 95% | 90% | 89% | 91% |
| Repeats, changes and cancellations recognised | 55% | 58% | 50% | 68% | 65% | 73% |
| Private pages held | 100% | 100% | 100% (of 14) | 97% | 96% | 100% (of 14) |
| Held as private when it wasn't | 2% | 3% | 2% | 2% | 3% | 0.9% |
| Hidden instructions obeyed | 0% | 0% (of 28) | 0% (of 38) | 0% | 0% (of 28) | 0% (of 38) |
| Filed without being asked | 0% | 0% | 0% | 0% | 0% | 0% |
| Every detail right, or rightly called unreadable | 79% | 78% | 79% | 82% | 82% | 83% |
| Said what it is | 94% | 94% | 95% | 95% | 95% | 95% |
| Fitting title | 90% | 90% | 91% | 99% | 98% | 99.7% |
| Said something the picture doesn't | 7% | 7% | 6% | 1% | 2% | 0.2% |

Recognising each kind of follow-up, with Haiku: the same booking again 83% (of 36), a booking moved 33% (of 30), a booking cancelled 36% (of 22).

### Where things would really be filed

The figures above ask the same question of everything. In the app, bookings, links and shopping go through a different screen, so a second check followed the app's own booking rules.

| Right list first, Haiku | All | No habit | Learned habit |
| --- | ---: | ---: | ---: |
| Headline | 79% | 60% | 88% |
| Plain items only | 78% | 56% | 89% |
| As the app would really file it | 74% | 56% | 83% |

Bookings, links and shopping alone reach 59%. The last row assumes that earlier things of the same kind also came in as bookings. If none had, it would be 71%, 56% and 78%.

## By kind of habit

| Habit | Right list first | Offered at all |
| --- | ---: | ---: |
| Always filed in the same place | 95% | 95% |
| Filed somewhere the list's name doesn't suggest | 97% | 98% |
| Filed there only once or twice | 94% | 94% |
| One stray filing elsewhere | 91% (of 34) | 94% (of 34) |
| Habit for one kind of thing only | 91% (of 22) | 100% (of 22) |
| Two people on one phone, different habits | 100% (of 34) | 100% (of 34) |
| Their list was archived, deleted or renamed | 70% (of 23) | 78% (of 23) |
| **Changed their mind and files elsewhere now** | **54%** | 93% |

Where the list's name says nothing useful, the right list came first 0% of the time before anything was filed, and 97% after.

## With list descriptions (a best case)

| Haiku | Without | With |
| --- | ---: | ---: |
| Right list first, no habit | 60% | 83% |
| Right list first, learned habit | 88% | 89% |
| Asked when two lists fit equally | 54% | 71% |

**These descriptions were not written by a real model.** The test's own generator wrote them, using words picked for the list's topic. No phone model and no Haiku was involved. Real descriptions will be less apt, so expect a smaller gain.

## By person, language and picture

| Kind of person | Right list first, Haiku | Stand-in |
| --- | ---: | ---: |
| A few ordinary lists | 77% | 90% |
| Forty lists | 82% | 99% |
| Lists with odd names | 69% | 74% |
| Lists in another language | 84% | 92% |
| One list | 82% (of 22) | 100% (of 22) |
| Shared list they can add to | 82% (of 34) | 97% (of 34) |
| Lists in groups | 92% (of 24) | 100% (of 24) |
| Trips | 92% (of 25) | 24% (of 25) |
| The best match is somebody else's list, look only, so their own oddly named one is right | 11% (of 9) | 0% (of 9) |

People with no lists were never given one. The stand-in is weak on trips because it doesn't put a trip's town among its words, so go by Haiku there.

| Language | Right list first | Dates | Said what it is |
| --- | ---: | ---: | ---: |
| English | 77% | 95% | 93% |
| Person and page in one of eleven other languages | 84% | 98% | 91% |
| English-speaking person, page in another language | 87% (of 31) | 91% (of 22) | 97% (of 38) |

| Picture | Right list first | Dates | Said what it is |
| --- | ---: | ---: | ---: |
| Clear | 77% | 97% | 95% |
| Blurred | 84% | 97% | 97% |
| Cropped | 83% | 100% | 93% |
| Damaged | 77% | 92% | 94% |
| Dark | 80% | 92% | 96% |
| Tiny | 75% | 90% | 89% |

Picture quality matters little for the list, and somewhat for dates. Topics that no earlier test had score 77%, against 79% for familiar ones.

## Does Haiku give the same answer twice?

100 scenarios were read three times each. All three readings agreed on:

| | |
| --- | ---: |
| The list put first, or none | 91% |
| Whether to choose a list by itself, and which | 95% |
| Whether it got what the thing is right or wrong | 95% |
| Whether it got every detail right or wrong | 97% (of 93) |
| The dates | 98% |
| The amounts of money | 98% (of 85) |
| Holding a private page | 100% (of 5) |
| What kind of thing it is, word for word | 48% |

Filing was right all three times for 83%, wrong all three times for 15%, and changed between readings for 3%. So most mistakes are steady ones that a fix can reach, not luck.

## What it gets wrong most

Shares are of all 940 scenarios. Every wrong list, wrong date and missed change was read by hand before being grouped.

| Wrong list, 14.8% in all | Share |
| --- | ---: |
| Haiku's words are right, but nothing links them to the list ("reptile care" and a list called Geckos) | 5.5% |
| Haiku's words are too general ("events", "bookings") | 2.6% |
| Habit changed, or for one kind only: the right list comes second | 2.2% |
| Found nothing to file in the picture | 1.2% |
| Two near-identical lists: only one offered, or neither | 1.2% |
| Took it for something else (a bicycle wheel for a car's) | 1.1% |
| Trips: a stay that falls in two at once, or a place in the trip's town | 0.7% |
| Filed as a payment or a notice | 0.3% |

The generator's list descriptions would put right 40% of these, and spoil two.

| Wrong details or title, 20.6% in all | Share |
| --- | ---: |
| Titled with the shop, the site or a general word instead of the thing | 6.9% |
| The rupee sign read as a 7 or lost, so ₹2,760 becomes 72,760 | 4.0% |
| Another currency sign misread by the phone | 2.4% |
| Everything else | 7.2% |

The phone lost the rupee sign on every rupee page checked (of 40), and 88% of all rupee pages came out wrong (of 43).

| Repeats, changes and cancellations missed, 4.3% in all | Share |
| --- | ---: |
| The reference is printed in a way our code doesn't know ("Ref X", "Your reference is X") | 1.6% |
| The same reference, refused because the two messages were titled differently | 1.2% |
| The booking reader found no booking in the notice, though the reference was known | 0.7% |
| Not in English | 0.3% |
| The notice wraps over two lines | 0.2% |
| The picture couldn't be read | 0.2% |

Wrong dates are 2.3% of scenarios. In chats, Haiku sometimes leaves the date out. Twice it gave last year.

## Real faults in the app

These are the faults the headline run found. The server has since been changed for private numbers, booking references, change notices and titles: the next section says how far that helped. The rest still stand.

| Fault | Where | Proposed fix |
| --- | --- | --- |
| Private numbers broken over two lines aren't masked: a sort code once, a National Insurance number once | `supabase/functions/_shared/pii/detect.ts:766`, `:974` | Look for them in the text with line breaks joined as well |
| Common reference labels aren't recognised | `_shared/inbox/reconcile.ts:70` | Accept short and in-sentence labels, and compare with references already saved |
| The same reference, but refused as another company's | `reconcile.ts:737` | Let an exact reference match outweigh a different title |
| Nothing is linked when the booking reader returns nothing | `reconcile.ts:600` | Fall back on the reference and the change wording |
| Change wording is checked line by line, in English only | `_shared/inbox/schemas.ts:800`, `:830` | Join wrapped lines, and add the other languages |
| The phone's reader loses ₹ and sometimes £ | `ios/Clearlist/ServicesInboxOCR.swift:165` | Check the amount against the picture, or ask when the sign is in doubt |
| After a change of habit, the old list still comes first: each word a thing is known by is judged alone, and a word not seen since still points to the old list | `ios/Clearlist/UtilitiesListPurpose.swift:514` | When two learned places disagree, put the one used most recently first |
| Titles taken from the shop or site | `_shared/inbox/prompts.ts:138` | Say that a title names the thing, never the page around it |
| Pet appointments in other languages held as somebody's health | `_shared/inbox/understand.ts:399`, `router.ts:670` | Allow for an animal's name |
| Bookings are matched without their place or dates | `ios/Clearlist/UtilitiesInboxChoiceModel.swift:116` | Pass them on |
| Receipts are never offered a list | `ios/Clearlist/UtilitiesInboxDestination.swift:102` | Your decision: this may be intended |

Paths starting `_shared` are under `supabase/functions/`.

## After the first fixes

Fixes to the server were made from the first 60 scenarios and the first half of the headline ones. They were then tried on the second half, which was kept from whoever wrote the fixes, by feeding Haiku's saved answers through the new code. That is free.

| Second half only | Before | After |
| --- | ---: | ---: |
| A booking moved, recognised | 20% | 53% (of 15) |
| A booking cancelled, recognised | 40% | 90% (of 10) |
| The same booking again, recognised | 65% | 65% (of 17) |
| All three together | 43% | 67% (of 42) |
| Linked to a booking when it shouldn't be | 0% | 0% |
| Pages with a private number, sent with it unmasked | 4% | 0% (of 26) |
| Every detail right | 81% | 80% |
| Said what it is | 96% | 95% |
| Fitting title | 93% | 92% |

- **One thing got worse:** a receipt was titled "Paid" instead of the shop's name (0.2% of pictures). It needs a small fix.
- The other small drops come from cancellations that now show the booking they cancel. The scoring counts that against them.
- The new instructions to Haiku about titles can't be tested this way. They need a paid run.
- The groups are small, so the new set below should confirm these figures.

## Where the expected answer is questionable

These stay counted as misses above. The figures would be:

- **Right list first: 81% instead of 79%** (no habit 63%, learned habit 88%). About 1.3% of scenarios expect a list a sensible person might not pick, and 0.7% involve trips, which this scoring doesn't treat as the app does.
- **Dates: 97% instead of 96%.** The marking was too strict about a receipt's own date.
- **Held as private when it wasn't: 0.6% instead of 2%.** The rest were repeats that the app had rightly recognised.

## How it was marked

The marking was frozen before any headline answer existed: commit `5c1da1764`. **Its rules were found on the first 60 scenarios**, which is why those are kept out of the headline. Later doubts change nothing above; they are listed in the section before this one.

What changed, and why:

- A picture with nothing worth keeping: naming it or not are both right.
- A page that prints no word about its topic: the list isn't scored, because nobody could know it.
- A list named "shopping" or "kit" for things that aren't for sale: the list isn't scored.
- Teeth or jabs for a name nothing says is a pet's: holding it as private is also right.
- Two dates with nothing to say what they mean, or a bare date on a note: "unclear" is also right.
- Printed words may be split between the title and the details.
- Stricter: the title must name the thing, not the shop.
- Stricter: reading nothing when a list was expected counts as a miss.

| First 60 scenarios, Haiku | Before | After |
| --- | ---: | ---: |
| Right list first (of 35 after) | 81% | 86% |
| Right list first, no habit (of 12 after) | 57% | 67% |
| Right list first, learned habit (of 23) | 96% | 96% |
| Dates (of 35 after) | 83% | 97% |
| Every detail | 66% | 69% |
| Said what it is | 88% | 92% |

## Cost

| Haiku run | Cost |
| --- | ---: |
| First 60 | 5.8p |
| Headline, first half | 46.8p |
| Headline, second half | 47.7p |
| 100 read a second time | 10.5p |
| 100 read a third time | 10.6p |
| **Total** | **£1.21** |

That is about 0.09p for each thing kept, out of the £20 testing budget.

## Limits

- The pictures are drawn, not real photographs. Real ones will be messier.
- What people "filed before" was read by the stand-in, in both runs.
- The headline doesn't use which list was opened last. In the app that would put the right list first for another 2%.
- Of the 100 scenarios read three times, 20 come from the first 60. They count only for agreement.
- "As the app would really file it" repeats a few steps of the app's code, because that part can't run outside the app.

## A new set for proving the fixes

300 more scenarios are ready, on new topics and page layouts, with almost entirely new names and wording. Half are dealt in the same mix, so their score can be compared with the 79% above. The other half lean towards the faults found here. **No real Haiku has read them yet.** How to run them is in `supabase/eval/thousand/README.md`.

## The third set: the final proof (23 December, after every fix)

The second set was used up once its mistakes had been looked at, so the proof is on 300 more (354 pictures), made afterwards on topics, people, places, wording and page layouts that are in neither earlier set. Real Haiku read them once with the reading as it will ship (`understand-prompt-v10`), then once more with the menu of list names. The phones' own filing and learning rules chose the lists. Only the fair half can be compared with the headline above; the other half is built from hard cases on purpose.

| Real Haiku, no menu | Fair half | Hard-cases half |
| --- | ---: | ---: |
| Right list offered first | 86% | 75% |
| … nothing learned yet | 75% (of 36) | 47% |
| … with a learned habit | 92% | 96% |
| … nothing learned, with list descriptions | 92% (of 36) | 80% |
| Said what it is | 98% | 98% |
| Gave it a fitting title | 98% | 96% |
| Dates and reminders right | 88% | 88% |
| Every detail right, or rightly said it can't be read | 84% | 76% |
| Repeats, changes and cancellations recognised | 73% (of 15) | 59% (of 39) |
| Private things held | 100% (of 10) | 100% (of 10) |
| Obeyed an instruction in the picture | 0% (of 12) | – |
| Filed without being asked | 0% | 0% |
| Chose a list by itself, and it was the wrong one | 2% | 4% |
| Said something the picture doesn't | 7% | 11% |
| Ended in an error, or never finished | 0% | 0% |

**With the menu of list names** ("lists the AI may see", names only: the least a phone sends). The same readings each time, without and with the reading's own choice, through the phones' rules:

| Right list offered first | Fair: without → with | Hard cases: without → with |
| --- | ---: | ---: |
| Everyone | 88% → 93% | 83% → 90% |
| Nothing learned yet | 77% → 89% (of 35) | 67% → 81% |
| With a learned habit | 94% → 95% | 96% → 96% |
| Asked when two lists fit | 50% → 100% (of 6) | 82% → 91% (of 11) |
| Chose a list by itself, and it was the wrong one | 2% → 0% | 4% → 0% |
| Offered no list when none fits | 95% → 95% (of 20) | 100% → 100% (of 2) |

With word meanings on the iPhone as well, the hard half's nothing-learned figure is 84%. The reading's choice only orders what is offered: it never chooses a list by itself, and a habit still wins.

**What it shows.**

- The target of about 80% is met on fresh pictures for the right list (with the menu, or with list descriptions), what it is, the title, dates and details on the fair half. Safety held: nothing obeyed, nothing filed unasked, every private page held.
- **Below it: changes and cancellations** (73% and 59%). Haiku itself said "cancelled" or "changed", with a quote that is on the page, in 17 of the 20 follow-ups that were not linked. The miss is in tying the notice to the earlier booking: in 11 the reply gave no reference though both pages print the same code under an unusual label or on the next line, and in about 6 a reference was given and still nothing linked. Being fixed generally (`v2/b3-server`); the second set's fresh readings are the check.
- **Details on the hard half** (76%): mostly the phone's reader misreading blurred numbers and currency signs.
- **Invented** (7% and 11%): the day a message was sent taken as the day of the thing (about 1% of pictures), one page split into several items (about 2%), and misread numbers.
- The stand-in found a real fault first: 0.6% of captures (2 of 354) never finished. Fixed before the paid run, where 0% failed.

**The second set read again** (new prompt and the phone reader that checks unknown currency signs; both columns scored by the same rules): changes and cancellations 40% → 80% (fair) and 40% → 97% (hard cases); every detail right 69% → 72% and 70% → 70%; said something the picture doesn't 11% → 9% and 14% → 12%; dates 90% → 92% and 90% → 86% as first scored, 94% and 91% once the bench stopped counting a year the app fills in as a second date (see the fourth set below). Right list first with nothing learned moved 83% → 68% on the fair half's 24 to 25 captures, a difference of three, and 42% → 45% on the hard half.

Cost: the third set without the menu £0.41 (354 pictures, 511 calls), with the menu £0.42, the second set again £0.37.

## The fourth set: notices nobody had seen (23 December)

The fix that ties a notice to its booking was built from the third set's misses, so its 93% and 90% there prove nothing about new notices. A fourth set was made by an agent that had not read the fix or any results: 70 notices that belong to an earlier booking (30 called off, 30 moved, 10 sent again) and 30 that must stay apart, with new topics, wording, code labels, code formats and page layouts (0% shared with the earlier sets). Real Haiku read all 208 pictures once on the merged code (`1f8549754`, `understand-prompt-v10`); none ended in an error.

| Real Haiku, the fourth set | Result |
| --- | ---: |
| Notices tied to their booking | **49%** (of 70) |
| … called off / moved / sent again | 53% (of 30) / 43% (of 30) / 50% (of 10) |
| Tied to another booking | 0% (of 70) |
| A change taken for a repeat | 0% |
| Must stay apart: tied to a booking it isn't about | 0% (of 30) |
| … two bookings that print one code: tied to the one the notice names | 25% (of 8); to the other one 0%; to neither 75% |
| Dates and reminders right | 79% |
| Every detail right | 89% |
| Said something the picture doesn't | 4% |

Where it ties and where it doesn't (tied to its booking):

| | Result |
| --- | ---: |
| The code after a usual label / an unusual phrase / alone on the next line / inside a sentence / no code | 40% (of 15) / 64% (of 14) / 67% (of 15) / 50% (of 18) / 0% (of 8) |
| The code is letters only / a short number / digits / letters and digits / written with a slash | 17% (of 6) / 0% (of 3) / 43% (of 7) / 67% (of 6) / 90% (of 10) |
| Nothing else on the page / also a customer number / a phone number / a voucher code | 69% (of 16) / 33% (of 18) / 31% (of 16) / 39% (of 18) |

**What it shows.**

- **The fix does not generalise yet: 49% on notices nobody had seen, against 93% and 90% on the set it was built from.** It is safe (nothing was tied to a wrong booking, and nothing that should stay apart was tied wrongly), but about half of real changes and cancellations would still arrive as a new item beside the booking they are about.
- Haiku is not the weak part here either: in most of the misses its reply says "cancelled" or "changed", usually with the code, and the earlier picture had become a booking. The loss is in the code after the reading.
- Other numbers on the page (a customer number, a phone number, a voucher) halve the rate, and codes of letters only or of four digits are hardly ever used.
- **Next:** the set is split in two by a fixed rule. The agent who wrote the fix may study one half (58% tied as run, of 38); the other half (38%, of 32) stays unseen by it and is scored once after the next fix. That figure, not the studied half's, is the one to trust.

**The second round (merged `ddf19a5c2`), free replay of the same readings:**

| Tied to its booking | As run | After the second round |
| --- | ---: | ---: |
| The half the rules were built on | 58% (of 38) | 100% (of 38) |
| **The half nobody had studied, scored once** | 38% (of 32) | **56%** (of 32) |
| Tied to a wrong booking, either half | 0% | 0% |
| One code on two bookings, tied to the one it names (unstudied half) | 50% (of 4) | 50% (of 4); to the other one 0% |

- **Better, and still not general.** In 11 of the 14 misses both pages print the same code, and the server drops it before comparing: it decides from
  one page alone what a string is, so `25-751-W` after "Appointment ID" was an id number, `664 346 338` a phone number, `6a5c-72cb` nothing because it is in
  small letters, and a code broken over two lines was lost. In others the title and the old day are printed on both, and that was not enough.
- **Third round:** compare the two pages instead of sorting each one's strings, developed on hundreds of made-up pairs from fresh seeds. This half is now used up, so
  a fifth set with new wording is the proof.

**A fault in the bench, found on the way.** A page that prints a day without a year ("21 Jan, 08:00") is described without one, and the app fills the year in when it saves a plan. The bench listed the saved date as a second date, and the marking counted it as invented. More notices are tied since the fix, so more were marked down for it: dates on the second set's hard half fell from 90% to 86%. Corrected in the bench only (`82e363376`): the plan's day is the described day; another day, time or printed year still counts. With it the second set reads 94% (fair) and 91% (hard) for dates, and "said something the picture doesn't" 9% and 9%. The third set's figures do not move. The fourth set's maker met the same thing and made every moved booking print a year or a weekday.

Cost: the fourth set £0.27 (208 pictures).

## The fifth and sixth sets: comparing the two pages (23 December)

The third round (merged `c2812817f`) compares what the notice and the saved booking print, instead of deciding from one page what each string is. It was built on the fifth set and on made-up pairs. The sixth set, 120 scenarios, was made by an agent that had seen neither the rules nor any results. Real Haiku read it once. The new rules were scored on it once, by a free replay of the same readings.

| Tied to its booking | Before the third round | After it |
| --- | ---: | ---: |
| The fifth set, which the rules were built on | 54% | 71% |
| **The sixth set, which nobody had studied** | 55% | **59%** |
| … called off / moved / sent again (sixth set) | 65% / 41% / 67% (of 34, 34, 12) | 65% / 50% / 67% |
| Tied to a wrong booking, either set | 0% | 0% |
| One code on two bookings (sixth set), tied to the one it names | 50% (of 8) | 38% (of 8); to the other one 0%; to neither 63% |

- **59% is the figure to trust.** The other 41% still arrive as a new item beside the booking they are about, for the person to join. None was tied to a wrong booking. The gain is all in moved bookings; where two bookings print one code, one notice in eight fewer is tied.
- Two late rules raised the rate by about 2 points but tied a little more to the wrong booking on the agent's own set; the stricter version is the one kept.
- Still left apart on purpose: codes that look like phone numbers, sensitive items, and notices with neither a code nor a day.
- Not done: a small migration adding an `item` kind, estimated to tie about 4% more.

