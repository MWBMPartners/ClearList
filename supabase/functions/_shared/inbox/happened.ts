// What a general reading says happened to the thing a capture is about (ClearList V2 UNI): that it was cancelled, or changed.
// Read from what the reading wrote down (its title, its kind, its short details), never from how the page words or lays out the
// notice: a page may say it in any way, and the reading names it in a few. Ordinary words of the languages the apps speak. It only
// ever leads to a suggestion about a booking the capture is known to be about by its reference (reconcile.ts). Pure.

import type { ItemFacts } from "./facts.ts";
import { norm } from "./prompts.ts";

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
type Described = { subjects: { title: string | null; facts: ItemFacts }[] };

/** What the reading says of the one thing it found. Nothing for several things: which of them it is isn't said. */
export function happened(u: Described | null | undefined): Happened {
  if (u?.subjects.length !== 1) return { cancelled: false, changed: false };
  const { title, facts } = u.subjects[0], kind = norm(facts.type ?? "");
  const said = [title ?? "", kind, ...(facts.concepts ?? []), ...(facts.fields ?? []).flatMap((f) => f.kind === "text" || f.kind === "choice" ? [f.text] : [])].map(norm)
    .filter((s) => s.split(/\s+/u).length <= 8 && !MAYBE.test(s));
  const is = (done: RegExp, noun: RegExp) => said.some((s) => done.test(s)) || (noun.test(kind) && !CONDITIONS.test(kind));
  const cancelled = is(CANCELLED, CANCELLATION);
  return { cancelled, changed: !cancelled && is(CHANGED, CHANGE) };
}
