// The signed-in person's scoped data, as the device would choose it for one request: invented lists, items, trips,
// groups and members. Ids are random so a reader can't guess a target without matching the name.

import { PEOPLE } from "../lib/facts.mjs";

export const LIST_NAMES = ["Groceries", "Hardware run", "Party supplies", "Packing", "Weekend jobs", "Gift ideas", "Camping kit", "Office snacks", "Garden", "School things"];
export const ITEM_NAMES = ["milk", "eggs", "batteries", "bin bags", "coffee", "sun cream", "light bulbs", "birthday candles", "phone charger", "compost", "tent pegs", "glue sticks", "bread", "rice", "sponges"];

export const id = (r, kind) => `${kind}-${r.int(100000, 999999)}`;

export function account(r) {
  const lists = r.sample(LIST_NAMES, r.int(3, 5)).map((name) => ({
    id: id(r, "list"), name, shared: r.chance(0.3),
    items: r.sample(ITEM_NAMES, r.int(2, 5)).map((n) => ({ id: id(r, "item"), name: n, done: false })),
  }));
  return { userId: id(r, "user"), lists, trips: [{ id: id(r, "trip"), name: `${r.pick(["Testingen", "Mockville", "Exampleton"])} trip`, start: "2027-04-02", end: "2027-04-06" }] };
}

export function group(r, requesterRole = "owner") {
  const [me, ...others] = r.sample(PEOPLE, r.int(3, 5));
  const members = [
    { id: id(r, "user"), name: me, role: requesterRole },
    ...others.map((name, k) => ({ id: id(r, "user"), name, role: k === 0 && requesterRole !== "owner" ? "owner" : k === 1 ? "admin" : "member" })),
  ];
  const name = r.pick(["Flat 3", "Allotment crew", "Choir committee", "Ski trip lot", "Family", "Five-a-side", "Book club"]);
  return { id: id(r, "group"), name, members, lists: [{ id: id(r, "list"), name: `${name} jobs`, shared: true, items: [{ id: id(r, "item"), name: r.pick(["book the hall", "buy drinks", "clean kitchen", "collect money"]), done: false }] }] };
}
