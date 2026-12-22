// The pools composed pictures are drawn from. Everything is invented; phones, domains, cards and codes are test ones.
const w = (s) => s.split("|");

export const ADJ = w("Amber|Crooked|Quiet|Copper|Salted|Little|Hollow|Northern|Second|Velvet|Painted|Woolly|Brisk|Lantern|Mossy|Gilded|Paper|Rusty|Honest|Midnight|Pebble|Saffron|Marble|Wandering|Bright|Tin|Indigo|Feather|Drifting|Old|Silver|Thistle|Cobbled|Early|Sleepy|Juniper|Scarlet|Patient|Windward|Clover|Glass|Bramble|Smoky|Fallow|Peppery|Lopsided|Ochre|Merry|Tidal|Frosted");
export const NOUN = w("Heron|Kettle|Anchor|Orchard|Fox|Lantern|Teapot|Sparrow|Mill|Harbour|Compass|Acorn|Otter|Bell|Ladder|Thimble|Wren|Barrel|Quill|Meadow|Badger|Finch|Bridge|Loom|Magpie|Gable|Pear|Trout|Beacon|Hedge|Puffin|Furrow|Window|Saddle|Conker|Weir|Moth|Spindle|Oar|Chimney|Ferret|Plough|Button|Curlew|Pantry|Cobbler|Newt|Samphire|Dormouse|Anvil");
export const PLACE_A = w("Ash|Brack|Cald|Dun|Elder|Fen|Gorse|Hazel|Iver|Kestle|Lark|Mar|Nether|Oster|Pen|Quen|Rook|Sel|Thorn|Under|Vell|Wick|Yarrow|Bel|Cray|Dray|Elm|Frith|Gwen|Holm");
export const PLACE_B = w("bury|combe|ford|mouth|stead|wick|ley|holt|haven|marsh|by|thorpe|garth|well|cross|pool|den|hythe|ridge|over");
export const PLACE_KIND = w("Hall|Rooms|Yard|Arcade|Corn Exchange|Studio|Barn|Pavilion|Chapel|Library Annexe|Boathouse|Works|Green|Institute|Playhouse|Loft|Glasshouse|Depot|Row|Wharf");
export const STREET = w("Lane|Row|Walk|Street|Mews|Terrace|Passage|Close|Hill|Parade");
export const FIRST = w("Ada|Bo|Cyril|Dilys|Ewan|Fenna|Gus|Hollis|Ines|Jory|Kit|Lior|Mabel|Ned|Oona|Piet|Quill|Rhea|Sten|Tamsin|Ula|Vesna|Wim|Yara|Zeb|Anouk|Brisa|Cosmo|Delia|Emre");
export const LAST = w("Ambler|Birkett|Crouch|Dunmore|Estrel|Fairclough|Gaunt|Hollinshed|Imber|Jessop|Kettering|Lovage|Marlowe|Nettleship|Ormsby|Pask|Quarrie|Rainsford|Sallow|Tibbet|Underhay|Varley|Whitcombe|Yelland|Zobel|Arbour|Brindle|Coverley|Dray|Elsom");

// Things that can be bought, by topic. "name:wordings" where the wordings are what a reader may call it.
export const THINGS = {
  furniture: "footstool|stool,footstool;sideboard|sideboard,cabinet;bookcase|bookcase,shelves,shelf;coat stand|coat stand,rack;bench|bench;side table|table;armchair|chair,armchair;blanket box|box,chest;folding screen|screen,divider;plant stand|stand;mirror cabinet|mirror,cabinet;bed frame|bed",
  lighting: "wall lamp|lamp,light;paper lantern shade|shade,lantern,light;desk lamp|lamp,light;string lights|lights;floor lamp|lamp,light",
  garden: "watering can|watering can,can;cold frame|cold frame,frame;wheelbarrow|wheelbarrow,barrow;hand trowel|trowel,tool;rose arch|arch;bird bath|bird bath,bath;cloche set|cloche;leaf rake|rake",
  plant: "rosemary|rosemary,plant,herb;foxglove|foxglove,plant;dwarf apple tree|apple,tree;snowdrop bulbs|snowdrop,bulb;fern|fern,plant;clematis|clematis,climber,plant;sage|sage,plant,herb;hydrangea|hydrangea,plant;olive tree|olive,tree;thyme plug plants|thyme,plant",
  diy: "socket set|socket,tool;spirit level|level,tool;wood filler|filler;masking tape|tape;hinge set|hinge;sanding block|sanding,sander;stud detector|detector,tool;sealant|sealant;clamp pair|clamp",
  gadget: "label printer|printer;e-reader|reader,e-reader;action camera|camera;portable speaker|speaker;power bank|power bank,battery,charger;smart plug|plug;keyboard|keyboard",
  appliance: "slow cooker|cooker;air fryer|fryer;coffee grinder|grinder;steam iron|iron;tower fan|fan;rice cooker|cooker,rice;food processor|processor",
  clothing: "rain jacket|jacket,coat;wool jumper|jumper,sweater;corduroy trousers|trousers,pants;walking socks|socks;canvas apron|apron;sun hat|hat;ankle boots|boots;fleece gilet|gilet,fleece,vest;pyjama set|pyjama,pajama",
  toy: "marble run|marble,toy;glove puppet|puppet,toy;wooden blocks|blocks,toy;magnetic tiles|tiles,magnet;kite|kite;jigsaw puzzle|jigsaw,puzzle;toy kitchen|kitchen,toy",
  gift: "scented candle|candle;leather journal|journal,notebook;chocolate box|chocolate;tea sampler|tea;silk scarf|scarf;enamel pin set|pin,badge;fountain pen|pen",
  bike: "bike lock|lock,bike;pannier bag|pannier,bag;helmet|helmet;cycle pump|pump;rear light|light,bike;saddle cover|saddle",
  car: "boot liner|liner,car;roof box|roof box,box;jump leads|leads,cable;car vacuum|vacuum,car",
  pet: "cat tree|cat,tree;dog towel|towel,dog;fish tank filter|filter,tank;hamster wheel|wheel,hamster;bird seed sack|seed,bird",
  craft: "weaving loom|loom;linocut kit|lino,kit;glaze set|glaze;embroidery hoop|hoop,embroidery;watercolour pans|watercolour,paint;yarn bundle|yarn,wool",
  packing: "packing cubes|packing,cubes;dry bag|bag;travel pillow|pillow;compact towel|towel",
  groceries: "olive oil tin|oil;sourdough starter jar|sourdough,starter;spice blend|spice;oat biscuits|biscuit,oat;apple juice crate|juice,apple",
  record: "cassette box set|cassette,music;songbook|songbook,book,music;turntable mat|mat,turntable",
};
export const MATERIAL = w("oak|beech|ash|walnut|birch ply|rattan|cane|brass|copper|enamel|stoneware|terracotta|linen|cotton|wool|waxed canvas|recycled steel|cork|bamboo|glass|felt|pine|aluminium|jute");
export const COLOUR = w("sage|ochre|slate|rust|cream|charcoal|teal|plum|mustard|forest|sand|cobalt|blush|olive|terracotta|chalk|ink|moss|clay|amber");

export const EVENTS = {
  gig: ["live music|gig,music,concert,band,live", "acoustic night|music,gig,acoustic,concert", "album launch|album,launch,gig,music", "brass concert|concert,brass,band,music", "choir concert|choir,concert,music", "jazz session|jazz,music,session,gig"],
  theatre: ["a new play|play,theatre,show", "puppet show|puppet,show,theatre", "one-person show|show,theatre,performance", "dance piece|dance,show,performance", "pantomime|panto,show,theatre"],
  comedy: ["stand-up night|comedy,stand-up", "improv evening|improv,comedy", "comedy tour|comedy,tour,show"],
  cinema: ["outdoor screening|film,screening,cinema", "short film night|film,cinema,screening", "classic film matinee|film,cinema,matinee"],
  festival: ["food festival|festival,food", "light festival|festival,light,lantern", "cider weekend|cider,festival", "literature festival|festival,literature,book"],
  community: ["jumble sale|jumble,sale", "coffee morning|coffee,morning", "litter pick|litter,pick,clean", "craft market|market,craft,fair", "quiz night|quiz", "plant swap|plant,swap", "open day|open day"],
  class: ["pottery taster|pottery,class,workshop", "bread workshop|bread,workshop,class", "dance class|dance,class", "repair workshop|repair,workshop", "foraging course|forag,course,walk", "sign painting day|sign,painting,workshop,course"],
  visit: ["exhibition|exhibition,show", "open gardens|garden,open", "heritage open day|heritage,open", "model railway show|railway,model,show"],
  walk: ["guided walk|walk,tour", "night walk|walk", "dawn chorus walk|walk,bird,dawn"],
};

export const APPOINTMENTS = {
  health: ["hearing test|hearing,test,appointment", "dental hygienist visit|dental,hygien,appointment", "podiatry appointment|podiat,foot,appointment", "vaccination|vaccin,jab", "massage|massage", "eye check|eye,optic"],
  pet: ["vet check|vet,check,appointment", "dog grooming|groom", "cat vaccination|vaccin,cat,vet"],
  car: ["car service|service,car", "tyre fitting|tyre,tire,fit", "windscreen repair|windscreen,repair"],
  bike: ["bike service|bike,service", "brake overhaul|brake"],
  appliance: ["chimney sweep visit|chimney,sweep", "appliance repair visit|repair,engineer,appliance", "meter engineer visit|meter,engineer"],
  class: ["piano lesson|piano,lesson", "driving lesson|driving,lesson", "climbing induction|climb,induction"],
};

export const FOOD = w("leek|fennel|chickpea|aubergine|beetroot|squash|mushroom|lentil|spinach|pear|plum|rhubarb|orange|almond|walnut|feta|ricotta|cod|chicken|tofu|barley|polenta|carrot|courgette|kale|apple|ginger|coconut|date|pistachio");
export const DISH = w("soup|stew|tart|traybake|salad|curry|gratin|risotto|crumble|cake|fritters|pilaf|galette|broth|dumplings|flatbread");
export const EXTRA_FOOD = w("garlic|onion|lemon|butter|olive oil|cumin|paprika|thyme|parsley|cream|stock|flour|eggs|honey|miso|chilli flakes|yoghurt|breadcrumbs|mustard|soy sauce");
export const BOOKS = w("Atlas|Ledger|Winter|Daughter|Cartographer|Orchard|Signal|Ferry|Archive|Garden|Letters|Tide|Harvest|Inheritance|Weather|Lamplighter");

// Unrelated words that surround the subject: menus, banners, neighbouring items.
export const CHROME = w("Home|Search|Basket (0)|Menu|Sign in|Saved|Share|Follow|Reply|Forward|Archive|Help|Orders|Today|Inbox|Explore|Profile|More|Back|Edit|Filter|Sort by|Reviews|Delivery & returns|Contact us|About|Cookie settings|Newsletter|Categories|New in");
export const CLUTTER = w("You may also like|Customers also viewed|3 new notifications|Free delivery over £40|Updated just now|12 comments|Typing…|Read 09:12|Battery saver on|Sponsored|Trending near you|Join the newsletter|4.6 ★ (212)|Seen by 8|Save for later|Recently viewed|Ask a question|Opening hours vary|Terms apply|Page 2 of 7|Translate|See all|Pinned|Draft saved|No new messages|Back to top|Download the app|Weekly digest|Was this helpful?|Report");
export const BANTER = ["did you see that sky this morning", "I owe you a coffee", "the printer is at it again", "ha, classic", "running ten minutes late sorry", "that made my week", "no idea, ask Jory", "the dog ate half a sock", "send photos!!", "it's raining sideways here", "call me when you're free", "love that for you", "who left the milk out", "nearly there", "so tired today"];
