// What a general reading says happened to the thing a capture is about (ClearList V2 UNI): that it was cancelled, or changed.
// The reading answers it itself (`change` in its reply), with the quote that tells it and the number the booking goes by. Where it
// doesn't, what it wrote down is looked at (its title, its kind, its short details) for ordinary words of the languages the apps
// speak. Never how the page words or lays out the notice. It only ever leads to a suggestion about a booking the capture is known
// to be about by its reference (reconcile.ts). Pure.

import type { ItemFacts } from "./facts.ts";
import { type PiiMap, restore } from "../pii/tokenise.ts";
import { bareCode, looksPersonal, strengthOf } from "./codes.ts";
import { norm, suspectLine } from "./prompts.ts";
import { holdsPersonal } from "./understand.ts";

const any = (...words: string[]) => new RegExp(`(?<!\\p{L})(?:${words.join("|")})(?!\\p{L})`, "u");
const CANCELLED = any("cancell?ed", "called off", "annulled", "storniert\\p{L}{0,2}", "abgesagt\\p{L}{0,2}", "annulliert\\p{L}{0,2}", "annul[ée]e?s?", "(?:cancel|anul)ad[oa]s?", "(?:annull|cancell)at[oaie]", "disdett[oaie]",
  "geannuleerde?", "afgezegd", "afgelast", "avbokat?d?", "avbokats", "inställ(?:d|t|da)", "aflyst", "afbestilt", "annulleret", "avlyst", "kansellert", "odwołan\\p{L}{1,3}", "anulowan\\p{L}{1,3}", "zrušen\\p{L}{0,2}", "stornován\\p{L}{0,2}", "iptal(?: edildi)?", "peruttu", "peruutettu");
const CHANGED = any("changed", "moved", "rescheduled", "amended", "postponed", "modified", "brought forward", "verschoben\\p{L}{0,2}", "verlegt\\p{L}{0,2}", "geändert\\p{L}{0,2}", "umgebucht", "(?:déplac|modifi|report|décal|avanc)ée?s?",
  "(?:cambi|modific|aplaz|reprogram|traslad|alter|remarc|adi|reagend)ad[oa]s?", "(?:spost|modific|cambi|rinvi|posticip|anticip)at[oaie]", "verplaatst", "gewijzigd", "verzet", "verschoven", "flytta[dt]", "flyttats", "ändra[dt]", "ändrats", "omboka[dt]",
  "flyttet", "ændret", "endret", "udskudt", "utsatt", "(?:przenies|zmien|przełoż)ion\\p{L}{1,2}", "przesunięt\\p{L}{1,2}", "změněn\\p{L}{0,2}", "přesunut\\p{L}{0,2}", "přeložen\\p{L}{0,2}", "değişti(?:rildi)?", "ertelendi", "taşındı", "siirretty", "muutettu");
/** As a kind of thing ("booking cancellation", "change notice"); a page of conditions is another kind. */
const CANCELLATION = any("cancell?ation", "stornierung", "absage", "annulation", "cancelación", "anulación", "cancelamento", "annullamento", "disdetta", "annulering", "avbokning", "aflysning", "avlysning", "odwołanie", "anulowanie", "zrušení", "storno", "iptali?");
const CHANGE = any("change", "amendment", "rescheduling", "änderung", "changement", "modification", "cambio", "modificación", "modifica", "alteração", "wijziging", "ändring", "ændring", "endring", "zmiana", "změna", "değişikliği?");
const CONDITIONS = any("policy", "terms", "conditions?", "insurance", "options?", "fees?", "how to", "bedingungen", "conditions", "condiciones", "condizioni", "condições", "voorwaarden", "villkor", "vilkår", "warunki", "podmínky", "koşulları");
/** "Free until 3 May", "can be moved": what may happen, not what did. */
const MAYBE = any("if", "unless", "until", "before", "free", "can", "cannot", "may", "might", "could", "not", "wenn", "bis", "kann", "nicht", "si", "sinon", "jusqu\\p{L}*", "peut", "hasta", "puede", "no", "fino", "può", "non", "até", "pode", "não", "tot", "kan", "niet", "inte", "ikke", "om", "nie", "można", "do", "ne", "lze", "değil");

export type Happened = { cancelled: boolean; changed: boolean };
type Described = { subjects: { title: string | null; facts: ItemFacts }[]; change?: Told };
/** What the reply says of a change, as it is kept beside the understanding. */
export type Told = { what?: "changed" | "cancelled"; reference?: string };

const squash = (s: string) => norm(s).replace(/[^\p{L}\p{N}]+/gu, "");
/** The reply's `change` as far as the content bears it out: the quote and the number have to be printed, however the lines break;
 *  a line that gives orders to a model tells nothing, and a number that is somebody's (a phone, a passport) is no booking's. Null for
 *  a reply without one, or one that says nothing. `haystack`: null for a picture, whose words can't be checked. */
export function toldOf(raw: unknown, haystack: string | null, map: PiiMap): Told | null {
  const c = (raw as { change?: { what: string; said: string; reference: string } } | null)?.change;
  if (!c) return null;
  const page = haystack === null ? null : squash(haystack), printed = (s: string) => squash(s) !== "" && (page === null || page.includes(squash(s)));
  const said = restore(c.said, map), number = bareCode(restore(c.reference, map));
  const what = (c.what === "changed" || c.what === "cancelled") && said.length <= 300 && printed(said) && !suspectLine(said) ? c.what : undefined;
  const reference = !holdsPersonal(c.reference) && !looksPersonal(number) && number.length <= 40 && strengthOf(number) && printed(number) ? number : undefined;
  return what || reference ? { ...(what ? { what } : {}), ...(reference ? { reference } : {}) } : null;
}
const toldAs = (strength: "strong" | "weak") => (u: Described | null | undefined): string[] =>
  typeof u?.change?.reference === "string" && strengthOf(u.change.reference) === strength ? [u.change.reference] : [];
/** The number the reading says the booking goes by. */
export const toldReference = toldAs("strong");
/** The same when it is short or only letters: it says which booking only together with something else. */
export const toldWeakly = toldAs("weak");

/** Whether the reading itself answered that something happened, with a quote the page prints. */
export const saysSo = (u: Described | null | undefined): boolean => u?.change?.what !== undefined;

/** Whether `word` says by itself that something was changed or cancelled. */
export const saysChange = (word: string): boolean => [CANCELLED, CHANGED, CANCELLATION, CHANGE].some((x) => x.test(norm(word)));

/** What the reading says happened. Its words count only for the one thing it found: of several, which one isn't said. */
export function happened(u: Described | null | undefined): Happened {
  if (u?.change?.what) return { cancelled: u.change.what === "cancelled", changed: u.change.what === "changed" };
  if (u?.subjects.length !== 1) return { cancelled: false, changed: false };
  const { title, facts } = u.subjects[0], kind = norm(facts.type ?? "");
  const said = [title ?? "", kind, ...(facts.concepts ?? []), ...(facts.fields ?? []).flatMap((f) => f.kind === "text" || f.kind === "choice" ? [f.text] : [])].map(norm)
    .filter((s) => s.split(/\s+/u).length <= 8 && !MAYBE.test(s));
  const is = (done: RegExp, noun: RegExp) => said.some((s) => done.test(s)) || (noun.test(kind) && !CONDITIONS.test(kind));
  const cancelled = is(CANCELLED, CANCELLATION);
  return { cancelled, changed: !cancelled && is(CHANGED, CHANGE) };
}
