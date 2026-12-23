# ClearList V2: blockers and owner actions

None of these stops Phases 1 to 3. Unblocked work continues around them.

| ID | Needed from the owner | What it affects | What happens meanwhile |
| --- | --- | --- | --- |
| B1 | **Approved 22 Dec, 12:25:** live AI tests with made-up material. No amount was named, so the £2 first suggested is the hard limit. The owner's idea: test in the simulator, with the AI call going through Supabase, where the key is. That needs one small temporary function there, used only for this test, which the owner approved on 22 December at 12:30, to be deleted when testing ends. Haiku only | Any figure for accuracy or cost, silent filing | The test images, the made-up account and the runner are built first |
| B2 | Approval for each production deployment | Every backend change. The move to Haiku is approved and live (22 December) | Migrations and functions are tested locally only |
| B3 | A yes or no on OpenAI, even for made-up test data | The Luna and Terra comparison | The adapter interface allows it; no OpenAI code is called |
| B4 | Keep or retire "use your own Anthropic key" | The brief wants no direct calls from the app; V1 has this feature | V1 unchanged. V2 features don't use it |
| B5 | Physical iPhone, Watch and Android testing | Share sheet, Siri, notifications, timers | Simulator and emulator results only, labelled as such |
| B6 | Deploy the CloudKit schema to Production when new fields are added | Personal data syncing between a person's own devices | Fields are additive; the app works without it on one device. The 15 fields: [OPERATIONS.md](OPERATIONS.md) |
| B7 | A provider for live hotel prices and availability | Live accommodation data | Places the person adds, with no prices invented |
| B8 | Apple's terms for showing Apple Maps places on Android's OpenStreetMap map | A trip-wide map on Android | The existing day map only |
| B9 | Legal review: privacy notice, impact assessment, processor terms | Release of AI, calendar and dietary features | Controls are built; compliance is not claimed |
| B10 | The Part 2 email brief and the six design images | Phase 9; visual comparison | Email stays off. The design follows the app's styles and the brief's words |
| B11 | How tests run at each deployment, since GitHub's checks aren't used | The brief's "on every deployment" gate | One local command, `scripts/release-check.sh`. The owner decides whether it must pass before every deployment |
| B12 | V1's outstanding items: deploy the lane change, website billing, CodeQL default setup | V1 only | Not part of V2 |
| B13 | **Yes, 23 Dec** (design: ARCHITECTURE A9). Should ClearList ask for full calendar access, so it can undo an added event and warn about clashes? | An in-app Undo for calendar entries | The system's own editor, with no permission and no Undo |
| B14 | **Yes, with V2's release, 23 Dec; V1 gets no update of its own.** Should the live inbox also remove cards, phones and email addresses written in the rarer ways the assistant's check now catches (Arabic or Hindi digits, `4111/1111/…`, `%40`, a number right after "Shop")? V1 sends these today | Nothing. It changes what the inbox sends, so it needs a yes and a run of the recorded requests | The inbox keeps V1's reading; the assistant uses the stricter one |
| B15 | Is the asker's agreement enough to send Anthropic what other members wrote on a shared list? Should an owner be able to keep a list out of Ask, or members be told? | Turning Ask ClearList on for shared lists | Built and off. A shared list goes only when the person picks it for that question. The privacy notice needs wording for Ask (with B9) |
| B16 | Should a private packing list count towards a shared trip? | The "Pack for …" count | Today only packing lists inside the trip count, and everyone on the trip can see those |
| B17 | May ClearList keep each person's allergies and diet, and who may see them? This is health information, so it needs a yes and B9 | "Use recorded allergies and diets" in the dinner-party journey | Recipes keep their own allergen notes. No person's needs are stored or guessed |
| B18 | Is one switch for all of V2 on the phone enough? The brief asks for one per area. On the server, AI and inbox destinations have switches; projects, meals, cooking and trips are guarded by access rules only | Turning one area off without the others | One switch on the phone. Any area's server part can be left undeployed |
| B19 | Should reading receipts and V1's trip AI move behind the same spending limit and breaker as the inbox and Ask? They have counts per person today | A single limit on all AI money | V1 unchanged |
| B20 | **The privacy page: agreed 22 Dec**, drafted in `web/src/pages/Legal.tsx`, to be published with V2. **Location wording agreed 23 Dec.** Still open: a line about it in the privacy notice. On Android, looking for a photo's place sends the position to the phone's map service, normally Google's | Location at capture (UNI-05) in a release | Built and off. The app works without it |
| B21 | Apple's and the map providers' terms on keeping a place found by search | Keeping a found place's details | Only the name, address and pin the person confirms are kept, as V1 already does for plans |
| B22 | Filing things of any kind without a tap | Nothing files by itself on the general path | It needs about 300 independent live results with no mistake (B1). Until then, one tap |
