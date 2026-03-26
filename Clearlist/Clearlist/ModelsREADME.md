# Models

This folder contains SwiftData model classes for the Clearlist app.

## Model Overview
### 🗂️ ClearList
The main list container model representing a complete list (grocery, to-do, packing, etc.).

**Properties:**
- `id`: Unique identifier
- `name`: List name (e.g., "Weekly Groceries")
- `emoji`: List emoji icon
- `listType`: Type of list (grocery, todo, packing, gift, general, mealPlan)
- `accentColorHex`: Custom accent color for the list
- `isPinned`: Whether the list is pinned to the top
- `isArchived`: Whether the list is archived
- `createdAt`: Creation timestamp
- `updatedAt`: Last modified timestamp

**Relationships:**
- `items`: Array of ListItem (cascade delete)
- `storeLayout`: Optional StoreLayout for custom aisle ordering

**Computed Properties:**
- `uncheckedCount`: Number of unchecked items
- `checkedCount`: Number of checked items
- `progress`: Completion progress (0.0 to 1.0)
- `totalCount`: Total number of items
- `estimatedTotal`: Sum of all item prices (if available)

### ✅ ListItem
Individual items within a list (e.g., "Bananas", "Call dentist").

**Properties:**
- `id`: Unique identifier
- `name`: Item name
- `emoji`: Item emoji icon
- `quantity`: Amount needed (default: 1)
- `unit`: Unit of measurement (default: "each")
- `category`: AisleCategory for organization
- `isChecked`: Whether item is checked off
- `checkedBy`: Name of person who checked it
- `checkedAt`: When it was checked
- `notes`: Optional notes about the item
- `estimatedPrice`: Estimated price for budgeting
- `isRecurring`: Whether this item recurs
- `recurringInterval`: How often it recurs (weekly, biweekly, monthly)
- `recipeSource`: Reference to recipe if applicable
- `addedBy`: Name of person who added it
- `sortOrder`: Custom sort order
- `createdAt`: Creation timestamp

**Relationships:**
- `list`: Inverse relationship to ClearList

**Computed Properties:**
- `quantityText`: Formatted quantity and unit display

### 🏪 StoreLayout
Custom aisle ordering for specific stores to optimize shopping routes.

**Properties:**
- `id`: Unique identifier
- `storeName`: Name of the store
- `aisleOrder`: Array of AisleCategory in the store's layout order

**Relationships:**
- `lists`: Lists using this store layout

## Enums

### ListType
Categories of lists with default emojis:
- `.grocery` → 🛒
- `.todo` → ✅
- `.packing` → 🧳
- `.gift` → 🎁
- `.general` → 📝
- `.mealPlan` → 🍽️

### AisleCategory
Grocery store departments with emojis and colors:
- `.produce` → 🥬 (green)
- `.meatSeafood` → 🍗 (red)
- `.dairy` → 🥛 (blue)
- `.bakery` → 🍞 (orange)
- `.cannedPantry` → 🥫 (brown)
- `.frozen` → 🧊 (cyan)
- `.beverages` → 🥤 (purple)
- `.snacks` → 🍿 (yellow)
- `.spicesCondiments` → 🧂 (pink)
- `.household` → 🏠 (gray)
- `.cleaning` → 🧹 (mint)
- `.healthPharmacy` → 💊 (red)
- `.other` → 📦 (secondary)

### RecurringInterval
How often items repeat:
- `.weekly` → "Weekly"
- `.biweekly` → "Every 2 Weeks"
- `.monthly` → "Monthly"

### ItemUnit
Units of measurement with abbreviations:
- `.each` → "ea"
- `.kg` → "kg"
- `.lb` → "lb"
- `.g` → "g"
- `.oz` → "oz"
- `.L` → "L"
- `.ml` → "ml"
- `.pack` → "pk"
- `.bunch` → "bn"
- `.dozen` → "dz"

## Usage Example

```swift
// Create a new grocery list
let groceryList = ClearList(
    name: "Weekly Shopping",
    emoji: "🛒",
    listType: .grocery,
    accentColorHex: "#34C759"
)

// Add items to the list
let bananas = ListItem(
    name: "Bananas",
    emoji: "🍌",
    quantity: 6,
    unit: "each",
    category: .produce
)

let milk = ListItem(
    name: "Milk",
    emoji: "🥛",
    quantity: 1,
    unit: "L",
    category: .dairy,
    estimatedPrice: 3.99
)

groceryList.addItem(bananas)
groceryList.addItem(milk)

// Check progress
print("Progress: \(groceryList.progress * 100)%")
print("Items remaining: \(groceryList.uncheckedCount)")
```

## Files

- `Enums.swift` - All enum types used across models
- `ClearList.swift` - Main list container model (renamed from List.swift)
- `ListItem.swift` - Individual list item model
- `StoreLayout.swift` - Store aisle layout model (renamed from Category.swift)

