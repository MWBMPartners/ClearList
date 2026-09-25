export const LIST_TYPES = [
  { id: "grocery", label: "Grocery", emoji: "🛒", color: "#34C759" },
  { id: "todo", label: "To-do", emoji: "✅", color: "#007AFF" },
  { id: "packing", label: "Packing", emoji: "🧳", color: "#FF9500" },
  { id: "gift", label: "Gift ideas", emoji: "🎁", color: "#FF2D55" },
  { id: "general", label: "General", emoji: "📝", color: "#8E8E93" },
] as const;

export type ListTypeId = (typeof LIST_TYPES)[number]["id"];

export function listTypeMeta(id: string) {
  return LIST_TYPES.find((t) => t.id === id) ?? LIST_TYPES[4];
}

const KEYWORDS: { category: string; emoji: string; words: string[] }[] = [
  { category: "produce", emoji: "🥬", words: ["apple", "banana", "lettuce", "tomato", "carrot", "onion", "potato", "avocado", "berry", "lemon", "lime", "spinach", "broccoli", "pepper", "cucumber", "garlic", "grape", "orange"] },
  { category: "meatSeafood", emoji: "🍗", words: ["chicken", "beef", "pork", "fish", "salmon", "turkey", "bacon", "sausage", "steak", "prawn", "shrimp", "mince"] },
  { category: "dairy", emoji: "🥛", words: ["milk", "cheese", "yogurt", "yoghurt", "butter", "cream", "egg", "eggs"] },
  { category: "bakery", emoji: "🍞", words: ["bread", "bagel", "croissant", "muffin", "roll", "baguette", "cake"] },
  { category: "cannedPantry", emoji: "🥫", words: ["rice", "pasta", "beans", "flour", "sugar", "cereal", "oat", "oil", "tuna", "soup", "sauce"] },
  { category: "frozen", emoji: "🧊", words: ["frozen", "ice cream", "pizza"] },
  { category: "beverages", emoji: "🥤", words: ["water", "juice", "coffee", "tea", "soda", "wine", "beer", "cola"] },
  { category: "snacks", emoji: "🍿", words: ["crisp", "chip", "chocolate", "biscuit", "cookie", "nut", "popcorn"] },
  { category: "spicesCondiments", emoji: "🧂", words: ["salt", "pepper", "ketchup", "mustard", "mayo", "spice", "honey", "vinegar"] },
  { category: "household", emoji: "🏠", words: ["battery", "foil", "wrap", "bag", "tissue", "bulb"] },
  { category: "cleaning", emoji: "🧹", words: ["soap", "detergent", "bleach", "sponge", "cleaner", "washing"] },
  { category: "healthPharmacy", emoji: "💊", words: ["vitamin", "plaster", "medicine", "shampoo", "toothpaste", "deodorant"] },
];

export function guessItem(name: string): { emoji: string; category: string } {
  const hay = name.toLowerCase();
  for (const row of KEYWORDS) {
    if (row.words.some((word) => hay.includes(word))) {
      return { emoji: row.emoji, category: row.category };
    }
  }
  return { emoji: "📦", category: "other" };
}

const CATEGORY_LABEL: Record<string, string> = {
  produce: "Produce",
  meatSeafood: "Meat & seafood",
  dairy: "Dairy & eggs",
  bakery: "Bakery",
  cannedPantry: "Canned & pantry",
  frozen: "Frozen",
  beverages: "Beverages",
  snacks: "Snacks",
  spicesCondiments: "Spices & condiments",
  household: "Household",
  cleaning: "Cleaning",
  healthPharmacy: "Health & pharmacy",
  other: "Other",
};

export function categoryLabel(category: string): string {
  return CATEGORY_LABEL[category] ?? "Other";
}

/** "2x milk" / "milk x3" → quantity + cleaned name. A bare "2 litres of milk" stays intact. */
export function parseQuantity(raw: string): { name: string; quantity: number } {
  const text = raw.trim().replace(/\s+/g, " ");
  const leading = text.match(/^(\d+(?:[.,]\d+)?)\s*[x×]\s+(.+)$/i);
  if (leading) {
    return { quantity: Number(leading[1].replace(",", ".")), name: leading[2].trim() };
  }
  const trailing = text.match(/^(.+?)\s+[x×]\s*(\d+(?:[.,]\d+)?)$/i);
  if (trailing) {
    return { quantity: Number(trailing[2].replace(",", ".")), name: trailing[1].trim() };
  }
  return { name: text, quantity: 1 };
}
