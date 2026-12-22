// The made-up accounts. `lists` is the whole account; `home` says, for each topic of a picture, which list is right:
// "id" the one list, "?a,b" the person must pick, "-" none fits (keep it). Nothing here is real.
// Each list: "id|name|kind|type|access|sharedWith|purpose". kind: list, group, project, trip. access: owner, edit, view.
// Items are ";" separated; a trailing " ✓" means ticked.

const L = (row, items, extra = {}) => {
  const [id, name, kind, type, access = "owner", sharedWith = "", purpose = ""] = row.split("|");
  return {
    id, name, kind, type, access, sharedWith: sharedWith ? sharedWith.split(",") : [], purpose: purpose || null, archived: false,
    items: items ? items.split(";").map((s) => ({ name: s.replace(/ ✓$/, ""), checked: s.endsWith(" ✓") })) : [], ...extra,
  };
};

const PEOPLE = [
  { id: "p-priyanka", name: "Priyanka Vell", email: "priyanka@example.com" },
  { id: "p-tobiah", name: "Tobiah Grent", email: "tobiah@example.org" },
];

export const MAIN = {
  id: "i-main", name: "Main account", locale: "en_GB", timeZone: "Europe/London", people: PEOPLE,
  lists: [
    L("m01|Big shop|list|grocery|owner|p-priyanka", "Oat milk;Eggs;Sourdough;Bananas;Tinned tomatoes;Chickpeas;Washing-up liquid;Coffee beans;Spring onions;Halloumi;Kitchen roll;Greek yoghurt;Limes;Basmati rice;Peanut butter;Frozen peas;Parmesan;Cat litter ✓;Bin bags ✓"),
    L("m02|Sunday pot thing|list|general|owner||Things to cook when there's time", "Aubergine miso stew;Leek and butter bean pie;Grandma's plum crumble;Black dal;Lemon drizzle;Mushroom barley risotto;Shakshuka;Flatbreads;Pumpkin gnocchi;Ribollita;Cardamom buns;Green goddess soup"),
    L("m03|Back room, finally|project|todo|owner|p-priyanka|Redoing the spare room into a study", "Sand the skirting;Paint sample: Damp Slate ✓;Measure alcove (94 cm);Desk under £180;Floor boards or cork?;Blackout blind 120 x 140;Fill nail holes;Second plug socket quote;Bookshelf brackets;Curtain pole;Warm white bulbs;Rug 160 x 230;Sell the futon;Radiator paint"),
    L("m04|Shed & mud|list|todo|owner||The garden and the little shed", "Order tulip bulbs;Repair water butt tap;Compost;Prune the fig;Slug collars;Sharpen secateurs;Seed potatoes;Trellis for jasmine;Bird feeder;Replace shed felt;Lavender by the path;Hose connector;Rhubarb crown"),
    L("m05|Noisy nights|list|general|owner||Gigs and club nights to go to", "The Velvet Harrows tour;Ask Tobiah about the folk all-dayer;Brass band at the Guildhall;Earplugs;Sister Meridian — spring;Quiet Engines listening party;Check railcard before booking;Nine Lanterns;Jazz at the Boathouse"),
    L("m06|Sit in the dark|list|general|owner|p-priyanka|Plays, films and comedy out", "The Lighthouse Accounts (play);Friday comedy at the Cellar;Open-air cinema;Panto tickets for the niblings ✓;Outer Fen Film Weekend;Dance thing Priyanka mentioned;Puppet Hamlet;Stand-up: Ola Brightwater"),
    L("m07|Shelf guilt|list|general|owner||Books to read or borrow", "A Weather of Herons;The Cartographer's Aunt;Salt Year;Mossgrove Lane;On Keeping Bees;Return library books;The Ninth Ferry;Small Hours Cookery;Night Trains of the North;The Understudy;Lichen: a field guide;Paper Orchard"),
    L("m08|Presents (don't look P)|list|gift|owner||Gift ideas for family and friends", "Juno: star projector;Dad: flat cap or decent torch;Priyanka: the green kettle;Mum: pottery voucher;Tobiah: seed tin;Nephew Arlo: wooden train;Gran: large-print puzzle book;Sam: running socks;Wrapping paper;Niece: watercolour set;Dad: whittling knife"),
    L("m09|Paperwork goblin|list|todo|owner||Bills, renewals and forms", "Renew contents insurance;Council tax direct debit ✓;Passport expires — check;TV licence;Boiler cover;Send meter reading;Self assessment;Cancel the streaming trial;Update electoral roll;Scan the deposit certificate;Water bill query;Domain renewal"),
    L("m10|Things with plugs|list|general|owner||Appliances, gadgets, warranties and manuals", "Dishwasher warranty;Kettle descaler;Router password card;Washing machine filter;Vacuum model number;Headphones receipt;Toaster (returned) ✓;Printer ink 305XL;Smart bulb hub manual;Dehumidifier;Fridge shelf replacement"),
    L("m11|Two wheels|list|todo|owner||Looking after the bike", "Brake pads;New inner tube 700x35c;Chain lube;Annual service in March;Front light charger;Bell;Mudguard stay;Register frame number;Saddle bag;Gear cable"),
    L("m12|Mothball admin|list|todo|owner|p-priyanka|Everything for the cat", "Flea treatment;Vet booster;Scratch post;Microchip details;Grain-free food;Cat sitter for May;Carrier with top opening;Claw clippers;Pet insurance renewal;Feather toy"),
    L("m13|Body MOT|list|todo|owner||Health appointments and prescriptions", "Dentist check-up;Optician — new lenses;Repeat prescription;Physio exercises;Flu jab ✓;Hearing test for Dad;Book blood test;Insoles;Sunscreen;Contact lens solution"),
    L("m14|Porthwenna week|trip|packing|owner|p-priyanka|Cottage holiday by the sea", "Wetsuits;Cottage keys info;Tide times;Crab line;Waterproofs;Boat trip?;Walk to the lighthouse;Cheese shop on the quay;Board games;Parking permit for the cottage", { dates: { start: "2027-05-08", end: "2027-05-15" }, place: "Porthwenna" }),
    L("m15|Lisbon, probably|trip|general|owner||Spring city break", "Flights;Somewhere to stay in Alfama;Tile museum;Tram 28;Pastel de nata crawl;Day trip to Sintra;Travel insurance;Adaptor;Fado night;Comfy shoes", { dates: { start: "2027-03-12", end: "2027-03-16" }, place: "Lisbon" }),
    L("m16|Dad's 70th|project|todo|edit|p-priyanka|Surprise party on 17 April", "Book the village hall ✓;Cake (lemon);Invite the bowls club;Playlist 1960s;Borrow trestle tables;Photo slideshow;Balloons — no, bunting;Caterer quotes;Speech;Parking for guests;Name badges"),
    L("m17|Allotment rota|group|todo|view|p-tobiah|The shared allotment's jobs", "Water week 1: Tobiah;Mow the paths;Order manure;Padlock code changed;Committee meeting;Netting over brassicas;Seed swap;Shared tools inventory"),
    L("m18|Flat 4 bins & bits|group|todo|edit|p-priyanka,p-tobiah|Shared jobs for the flat", "Green bin Thursday;Recycling bags;Buzzer fuse;Stair light;Parcel for Flat 2 ✓;Descale shower;Smoke alarm battery;Window cleaner cash"),
    L("m19|The usual suitcase|list|packing|owner||Packing list reused for trips", "Toothbrush;Charger;Passport;Socks;Swimming things;Book;Painkillers;Phone lead;Raincoat;Headphones;Sleep mask;Travel towel;Glasses case"),
    L("m20|Fork-worthy|list|general|owner|p-priyanka|Places to eat and drink", "The Pickled Heron;Noodle place on Cable Street;Ask about the Sunday roast at The Drover;Café Marisol;Ramen Kite;Bakery with the queue;Tapas for Tobiah's birthday;Tea room at the lock"),
    L("m21|Go and look|list|general|owner||Museums, walks, days out", "Salt marsh walk;Clockwork museum;Sculpture trail;Bluebell wood in April;Castle ruins;Planetarium late;Open studios weekend;Steam railway;Glasshouse at the botanics"),
    L("m22|Wardrobe gaps|list|general|owner||Clothes to buy and sizes", "Walking boots UK 7;Navy jumper M;Waterproof trousers;Wool socks;Linen shirt;Belt 34;Rain hat;Slippers;Interview blazer"),
    L("m23|Sofa queue|list|general|owner||Films and series to watch at home", "The Glasswright;Harbour Nights S2;A Quiet Ledger;Moth Season;Documentary about eels;Winter Post;Tin Crown S1"),
    L("m24|Wax and tape|list|general|owner||Records and music to buy", "Sister Meridian — Undertow LP;Quiet Engines EP;Needle replacement;Brass band compilation;Lantern Choir CD for Gran;Nine Lanterns cassette"),
    L("m25|Bertha (car)|list|todo|owner||The old estate car", "MOT due June;Screenwash;Tyre pressures;Parking permit renewal;Breakdown cover;Wiper blades;Dent quote;Insurance renewal August;Phone holder"),
    L("m26|Hands busy|list|general|owner||Pottery, knitting, printmaking supplies", "Stoneware clay 12.5 kg;4 mm circular needles;Indigo yarn;Lino cutters;Block printing ink;Glaze test tiles;Darning mushroom;Sketchbook A4;Kiln firing fee"),
    L("m27|Night school|list|general|owner||Courses and classes to join", "Portuguese beginners;Bread course;Life drawing Mondays;Bouldering induction;First aid refresher;Bookbinding Saturday;Sea swimming intro"),
    L("m28|Work odds|list|todo|owner||Loose work jobs", "Expenses for November ✓;Book meeting room;Renew staff pass;Slides for the 14th;Order standing desk mat;Reply to Morwenna;Conference abstract;Laptop sleeve"),
    L("m29|Kitchen (done!)|project|todo|owner||Old kitchen work, finished", "Worktop fitted ✓;Tiles ✓;Extractor ✓;Paint: Buttermilk ✓;Skip hire ✓", { archived: true }),
    L("m30|Hmm|list|general|owner", "Ask about the thing"),
  ],
  past: [["gig", "m05"], ["theatre", "m06"], ["comedy", "m06"], ["paint", "m03"], ["recipe", "m02"], ["book", "m07"], ["plant", "m04"], ["restaurant", "m20"], ["warranty", "m10"], ["bill", "m09"], ["craft", "m26"], ["record", "m24"]],
  home: {
    groceries: "m01", recipe: "m02", paint: "m03", flooring: "m03", furniture: "m03", lighting: "m03", diy: "m03", garden: "m04", plant: "m04",
    gig: "m05", theatre: "m06", cinema: "m06", comedy: "m06", book: "m07", library: "m07", gift: "m08", toy: "m08",
    bill: "m09", renewal: "m09", meter: "m09", appliance: "m10", warranty: "m10", gadget: "m10", bike: "m11", pet: "m12", health: "m13",
    cornwall: "m14", lisbon: "m15", "travel-other": "-", party: "m16", allotment: "-", flat: "m18", bins: "m18", packing: "m19",
    restaurant: "m20", cafe: "m20", visit: "m21", walk: "m21", museum: "m21", clothing: "m22", tv: "m23", record: "m24", car: "m25",
    craft: "m26", class: "m27", work: "m28", community: "?m06,m21", festival: "?m05,m21",
    delivery: "-", parking: "-", sign: "-", timetable: "-", property: "-", job: "-", note: "-", other: "-",
  },
};

const MORE = {
  m01: "Hummus;Porridge oats;Olive oil;Cheddar;Carrots;Foil;Soy sauce;Tea bags;Sparkling water",
  m02: "Okonomiyaki;Fennel salad;Rice pudding;Miso butter corn",
  m03: "Order primer;Sockets and faceplates;Picture rail;Chair for the desk",
  m04: "Net the strawberries;Rake leaves;Sow broad beans;Terracotta pots",
  m05: "Fen Folk Weekender;Choir in the car park",
  m06: "The Glass Harbour matinee;Improv night;Silent film with piano",
  m07: "The Salt Road;Ten Gardens;Half-Light Atlas",
  m08: "Priyanka: bath salts;Uncle Rafe: chutney;Teacher: notebook",
  m09: "Car tax reminder;Cancel gym;Claim train refund",
  m10: "Boiler manual;Camera battery;Sewing machine service",
  m11: "Pump;Spoke key;Reflective ankle bands",
  m12: "Litter tray liners;Photo for the passport-style tag",
  m13: "Refill water bottle;Ask about vitamin D;Foot clinic",
  m14: "Dog-friendly beach list (for Sam);Ice cream stall;Binoculars",
  m15: "Ginjinha;Viewpoint at sunset;Ferry across the river",
  m16: "Ice bucket;Guest book;Ask Gran about photos;Taxi home for Dad",
  m17: "Label the water cans;Fix the gate latch",
  m18: "Bleach;Lightbulb for the hall;Letter from the landlord",
  m19: "Plug bags;Umbrella;Earplugs",
  m20: "Dumpling stall Saturdays;The Copper Kettle breakfast",
  m21: "Lantern festival walk;Old waterworks tour",
  m22: "Gloves;Gym shorts",
  m23: "The Long Orchard;Puffin documentary",
  m24: "Gran's old hymns on CD",
  m25: "De-icer;Spare bulb kit",
  m26: "Wax resist;Apron",
  m27: "Calligraphy taster;Sign language level 1",
  m28: "Fill in the survey;Water the office plant",
};
for (const l of MAIN.lists) if (MORE[l.id]) l.items.push(...MORE[l.id].split(";").map((name) => ({ name, checked: false })));

export const SECOND = {
  id: "i-second", name: "Second account: plans by person", locale: "en_GB", timeZone: "Europe/London", people: [PEOPLE[1]],
  lists: [
    L("s01|Larder|list|grocery", "Rice;Miso;Butter;Apples;Tahini;Flour;Yeast"),
    L("s02|Dinners|list|general|owner||What to cook this month", "Dumplings;Fish pie;Kimchi pancakes;Soup rota"),
    L("s03|Going out|list|general|owner|p-tobiah|Anything with a date we might go to", "Quiz night;Spring ceilidh;Gallery late;The Velvet Harrows;Panto"),
    L("s04|House|project|todo|owner||Every job and purchase for the house", "Gutter;Paint hallway;New kettle;Sofa legs;Loft hatch;Lawn seed;Bathroom mirror"),
    L("s05|For Robin|list|gift", "Climbing chalk;Comic annual;Red mittens"),
    L("s06|For Mum|list|gift", "Hand cream;Garden kneeler;Radio"),
    L("s07|Admin|list|todo|owner||Money and forms", "Rent;Phone contract;Passport photos"),
    L("s08|Reading pile|list|general", "Salt Year;Two library holds"),
    L("s09|Holiday ideas|list|general|owner||Trips not booked yet", "Night train;Island hopping;Hut walk"),
    L("s10|Peaches (dog)|list|todo", "Worming tablets;New lead;Groomer"),
    L("s11|Me|list|todo", "Haircut;Running shoes;GP letter"),
    L("s12|Work|list|todo|owner", "Timesheet;Badge"),
  ],
  past: [["gig", "s03"], ["theatre", "s03"], ["restaurant", "s03"], ["paint", "s04"], ["garden", "s04"], ["gift", "s05"]],
  home: {
    groceries: "s01", recipe: "s02", paint: "s04", flooring: "s04", furniture: "s04", lighting: "s04", diy: "s04", garden: "s04", plant: "s04",
    gig: "s03", theatre: "s03", cinema: "s03", comedy: "s03", community: "s03", festival: "s03", book: "s08", library: "s08",
    gift: "?s05,s06", toy: "s05", bill: "s07", renewal: "s07", meter: "s07", appliance: "s04", warranty: "s04", gadget: "-", bike: "-",
    pet: "s10", health: "s11", cornwall: "s09", lisbon: "s09", "travel-other": "s09", party: "s03", allotment: "-", flat: "s04", bins: "s04",
    packing: "-", restaurant: "s03", cafe: "s03", visit: "s03", walk: "s03", museum: "s03", clothing: "s11", tv: "-", record: "-",
    car: "s07", craft: "-", class: "s11", work: "s12",
    delivery: "-", parking: "-", sign: "-", timetable: "-", property: "-", job: "-", note: "-", other: "-",
  },
};

export const THIRD = {
  id: "i-third", name: "Third account: a small workshop", locale: "es_ES", timeZone: "Europe/Madrid", people: [],
  lists: [
    L("t01|Compra|list|grocery", "Leche;Pan;Tomates;Aceite"),
    L("t02|Taller|project|todo|owner||Furniture repair workshop: materials and tools", "Lija 120;Cola de carpintero;Barniz mate;Sierra;Tornillos 4x40;Gafas"),
    L("t03|Clientes|list|todo|owner||Jobs for customers, parcels and invoices", "Silla de Benet;Factura abril;Recoger mesa"),
    L("t04|Inspiración|list|general|owner||Colours, woods, shapes and places to look at", "Azul cobalto;Feria de muebles;Museo del mueble"),
    L("t05|Casa|list|todo", "Bombillas;Fontanero;Seguro del hogar"),
    L("t06|Luz (hija)|list|todo", "Dentista;Zapatillas;Excursión"),
    L("t07|Cuando pueda|list|general|owner||Anything for free time", "Novela;Concierto;Receta de la abuela"),
    L("t08|Furgoneta|list|todo", "ITV;Ruedas;Seguro"),
  ],
  past: [["paint", "t04"], ["gig", "t07"], ["bill", "t03"]],
  home: {
    groceries: "t01", recipe: "t07", paint: "t04", flooring: "t02", furniture: "t02", lighting: "t04", diy: "t02", garden: "t05", plant: "t05",
    gig: "t07", theatre: "t07", cinema: "t07", comedy: "t07", community: "t07", festival: "t07", book: "t07", library: "t07",
    gift: "-", toy: "t06", bill: "?t03,t05", renewal: "t05", meter: "t05", appliance: "t05", warranty: "?t02,t05", gadget: "-",
    bike: "-", pet: "-", health: "t06", cornwall: "-", lisbon: "-", "travel-other": "-", party: "-", allotment: "-", flat: "t05", bins: "t05",
    packing: "-", restaurant: "t07", cafe: "t07", visit: "t04", walk: "t07", museum: "t04", clothing: "-", tv: "t07", record: "t07",
    car: "t08", craft: "t04", class: "t07", work: "t03",
    delivery: "t03", parking: "-", sign: "-", timetable: "-", property: "-", job: "-", note: "-", other: "-",
  },
};

export const ACCOUNTS = [MAIN, SECOND, THIRD];

/** The open bank's account shape (format.mjs), without archived lists, which nothing may be filed into. */
export const evalAccount = (a) => ({
  id: a.id,
  lists: a.lists.filter((l) => !l.archived).map((l) => ({ id: l.id, name: l.name, items: l.items.map((i) => i.name), purpose: l.purpose, shared: l.sharedWith.length > 0 })),
  past: a.past.map(([about, listId]) => ({ about, listId })),
});
